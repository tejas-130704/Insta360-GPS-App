package com.survey.s2p.survey360.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.survey.s2p.base.BaseActivity
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus
import com.survey.s2p.databinding.ActivitySurveyDashboardBinding
import com.survey.s2p.ext.instaCameraManager
import com.survey.s2p.pref.Pref
import com.survey.s2p.survey360.core.CameraReconnectHelper
import com.survey.s2p.survey360.core.GpsPointSample
import com.survey.s2p.survey360.core.GpsUtils
import com.survey.s2p.survey360.core.LiveGpsTracker
import com.survey.s2p.survey360.data.RecordingEntity
import com.survey.s2p.survey360.data.RecordingGpsPointEntity
import com.survey.s2p.survey360.data.Survey360Database
import com.survey.s2p.survey360.data.SurveyEntity
import com.survey.s2p.ui.capture.CaptureEvent
import com.survey.s2p.ui.capture.CaptureViewModel
import com.survey.s2p.survey360.core.UiSoundManager
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.arashivision.sdkcamera.camera.model.CaptureMode
import com.arashivision.sdkmedia.player.listener.PlayerViewListener
import com.arashivision.sdkmedia.work.WorkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class SurveyDashboardActivity : BaseActivity<ActivitySurveyDashboardBinding, CaptureViewModel>() {
    private var surveyId: Long = -1
    private var surveyAreaNameFromList: String? = null
    private var survey: SurveyEntity? = null
    private var activeRecordingStarted = false
    private var pendingStopRequested = false
    private var pendingStartAfterModeSwitch = false
    private var lastReplayTimeMs = 0L
    private var wasPrimaryConnected = false
    private var recordingWasInterrupted = false
    private var reconnectJob: Job? = null
    private var reconnectRecoveryRunning = false
    private var pendingRecordingRowId: Long? = null
    /** Set when we create a row for an interrupted recording (interrupt or FINISH); prevents duplicate row. */
    private var recordingRowCreatedForInterruptedSession = false
    /** Filenames (last path segment) on camera when we started this recording; used to detect the new file after stop. */
    private var cameraFilenamesBeforeRecording: Set<String> = emptySet()
    /** From snapshot: date (yyyyMMdd) and next index for predicted filename when real path is unavailable. */
    private var predictedNextFileDate: String? = null
    private var predictedNextFileIndex: Int? = null
    private var cameraFileResolverJob: Job? = null
    /** After interrupt: wait for camera reconnect (up to 150s), then stop capture and fetch filename. */
    private var interruptReconnectWaitJob: Job? = null
    /** Last connection error code so we can show it on the preview until user reconnects or retries. */
    private var lastCameraConnectErrorCode: Int? = null
    /** Last known recording duration from SDK (ms), used to match new camera file by duration. */
    private var lastRecordingDurationMs: Long = -1L
    /** Last time we received a RECORD_TIME heartbeat while recording (wall-clock ms). */
    private var lastRecordTimeEventMs: Long = -1L
    /** Watchdog that detects stalled RECORD_TIME while recording. */
    private var recordingHeartbeatJob: Job? = null
    private var batteryTooLowToRecord: Boolean = false
    private var sdHasSpaceForRecording: Boolean = true
    private var timeLimitExceededForCurrentRecording: Boolean = false
    private val liveGpsPoints: MutableList<GpsPointSample> = mutableListOf()
    private var latestGpsPoint: GpsPointSample? = null
    private val gpsTracker by lazy {
        LiveGpsTracker { point ->
            latestGpsPoint = point
            liveGpsPoints.add(point)
            runOnUiThread {
                binding.tvLiveGps.text = "Live GPS: ${formatGps(point.latitude)}, ${formatGps(point.longitude)}"
            }
        }
    }

    private companion object {
        /** Insta360: VID_yyyyMMdd_HHmmss_00_XXX.insv */
        private val INSV_FILENAME = Regex("""VID_(\d{8})_\d{6}_00_(\d+)\.insv""", RegexOption.IGNORE_CASE)
        /** Wait up to 150s after interrupt for user to reconnect; then try to fetch filename from camera. */
        private const val RECONNECT_WAIT_AFTER_INTERRUPT_MS = 150_000L
        private const val RECONNECT_POLL_INTERVAL_MS = 2_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surveyId = intent.getLongExtra(SurveyListActivity.EXTRA_SURVEY_ID, -1)
        surveyAreaNameFromList = intent.getStringExtra(SurveyListActivity.EXTRA_SURVEY_AREA_NAME)
        if (surveyId < 0) {
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        if (isPrimaryConnected() &&
            instaCameraManager.previewStatus != InstaCameraManager.PREVIEW_STATUS_OPENED
        ) {
            startReconnectRecoveryLoop()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) viewModel.closePreviewStream()
    }

    override fun initView() {
        binding.capturePlayerView.setLifecycle(lifecycle)
        // Use area name passed from the list immediately so we never show "Unknown survey"
        surveyAreaNameFromList?.let { binding.tvSurveyName.text = it }
        if (isPrimaryConnected()) {
            binding.capturePlayerView.postDelayed({
                if (!isFinishing && !isDestroyed && isPrimaryConnected()) {
                    viewModel.initCapture()
                }
            }, 800)
        } else {
            binding.cameraPlaceholder.visibility = View.VISIBLE
            binding.tvCameraStatus.text = "Camera: Disconnected"
            binding.tvRecordingState.text = "Recording: OFF"
            binding.tvLiveGps.text = "Live GPS: waiting..."
        }
        lifecycleScope.launch {
            survey = Survey360Database.get().surveyDao().getById(surveyId)
            val area = survey?.areaName ?: surveyAreaNameFromList
            val district = survey?.district
            val combined = when {
                !area.isNullOrBlank() && !district.isNullOrBlank() -> "$area, $district"
                !area.isNullOrBlank() -> area
                else -> null
            }
            if (!combined.isNullOrBlank()) {
                binding.tvSurveyName.text = combined
            }
        }
    }

    override fun initListener() {
        binding.btnReconnectCamera.setOnClickListener {
            CameraReconnectHelper.showReconnectDialog(this) { msg ->
                toast(msg)
                refreshStatus()
                if (msg.startsWith("Reconnecting camera")) {
                    startReconnectRecoveryLoop()
                }
            }
        }
        binding.btnStartRecording.setOnClickListener {
            if (!validateReadyToRecord()) return@setOnClickListener
            if (instaCameraManager.isCameraWorking) {
                toast("Recording already in progress")
                return@setOnClickListener
            }
            startLiveGpsTracking()
            val currentMode = kotlin.runCatching { viewModel.cameraOfflineData.currentCaptureMode }.getOrNull()
            if (currentMode == null) {
                viewModel.initCapture()
                toast("Initializing camera preview. Please wait...")
                stopLiveGpsTracking()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                snapshotCameraFilesBeforeRecordingSync()
                withContext(Dispatchers.Main) {
                    if (currentMode != CaptureMode.RECORD_NORMAL) {
                        pendingStartAfterModeSwitch = true
                        switchToRecordNormal(instaCameraManager.supportCaptureMode)
                    } else {
                        viewModel.startCapture()
                    }
                }
            }
        }
        binding.btnStopRecording.setOnClickListener {
            val cameraConnected = instaCameraManager.cameraConnectedType in arrayOf(
                InstaCameraManager.CONNECT_TYPE_WIFI,
                InstaCameraManager.CONNECT_TYPE_USB
            )
            if (!cameraConnected && (activeRecordingStarted || pendingStopRequested || viewModel.hasPendingStopSync())) {
                viewModel.queueStopOnReconnect()
                toast("Camera disconnected during recording. Reconnect camera; app will stop capture immediately.")
                return@setOnClickListener
            }
            if (instaCameraManager.isCameraWorking || activeRecordingStarted || pendingStopRequested || viewModel.hasPendingStopSync()) {
                lifecycleScope.launch {
                    pendingRecordingRowId = ensureMetadataRowForCurrentRecording()
                    pendingStopRequested = true
                    viewModel.forceStopCurrentRecordingFromUi()
                }
            } else {
                toast("No active recording")
            }
        }
        binding.btnManageRecordings.setOnClickListener {
            startActivity(
                Intent(this, RecordingManagementActivity::class.java)
                    .putExtra(SurveyListActivity.EXTRA_SURVEY_ID, surveyId)
            )
        }
    }

    override fun onEvent(event: BaseEvent) {
        super.onEvent(event)
        when (event) {
            is CaptureEvent.InitCaptureEvent -> {
                when (event.status) {
                    EventStatus.SUCCESS -> {
                        displayPreviewStream()
                        switchToRecordNormal(event.captureModeList ?: emptyList())
                        viewModel.applyLowLatencyPreviewProfile()
                    }
                    EventStatus.FAILED -> {
                        if (isPrimaryConnected()) {
                            toast("Unable to initialize camera preview")
                        }
                        binding.cameraPlaceholder.visibility = View.VISIBLE
                    }
                    else -> Unit
                }
            }
            is CaptureEvent.CameraPreviewStreamParamsChangedEvent -> {
                viewModel.cameraPreviewStreamParamsChanged(binding.capturePlayerView)
            }
            CaptureEvent.RestartPlayerViewEvent -> {
                if (!instaCameraManager.isCameraWorking &&
                    instaCameraManager.previewStatus == InstaCameraManager.PREVIEW_STATUS_OPENED &&
                    isPrimaryConnected()
                ) {
                    replayPreview()
                }
            }
            is CaptureEvent.RecordingInterruptedEvent -> {
                pendingStopRequested = true
                activeRecordingStarted = false
                recordingWasInterrupted = true
                binding.tvRecordingState.text = "Recording: INTERRUPTED"
                binding.tvRecordingState.setBackgroundColor(0x22F44336.toInt())
                toast(event.message)
                lifecycleScope.launch {
                    if (recordingRowCreatedForInterruptedSession) {
                        persistLiveGpsTrack()
                        stopLiveGpsTracking()
                        return@launch
                    }
                    pendingRecordingRowId = ensureMetadataRowForCurrentRecording(null)
                    recordingRowCreatedForInterruptedSession = true
                    persistLiveGpsTrack()
                    stopLiveGpsTracking()
                    startInterruptReconnectWait()
                }
            }
            is CaptureEvent.SwitchCaptureModeEvent -> {
                if (event.status == EventStatus.SUCCESS && pendingStartAfterModeSwitch) {
                    pendingStartAfterModeSwitch = false
                    viewModel.startCapture()
                } else if (event.status == EventStatus.FAILED) {
                    pendingStartAfterModeSwitch = false
                }
            }
            is CaptureEvent.UpdatePlayerViewParamsEvent -> {
                if (event.offsetData != null && event.stabOffset != null) {
                    binding.capturePlayerView.setOffset(event.offsetData, event.stabOffset)
                }
                if (event.windowCropInfo != null) {
                    binding.capturePlayerView.windowCropInfo = event.windowCropInfo
                }
                event.streamResolution?.apply {
                    var targetWidth = width
                    var targetHeight = height
                    if (width > 1920) {
                        targetWidth = 1920
                        targetHeight = (height * 1920) / width
                    }
                    val targetFps = if (fps > 30) 30 else fps
                    binding.capturePlayerView.setPreviewResolution(targetWidth, targetHeight, targetFps)
                }
            }
            is CaptureEvent.CameraCaptureEvent -> {
                when (event.status) {
                    CaptureEvent.CaptureStatus.WORKING -> {
                        activeRecordingStarted = true
                        pendingStopRequested = false
                        recordingWasInterrupted = false
                        pendingRecordingRowId = null
                        recordingRowCreatedForInterruptedSession = false
                        cameraFileResolverJob?.cancel()
                        interruptReconnectWaitJob?.cancel()
                        lastRecordingDurationMs = -1L
                        lastRecordTimeEventMs = System.currentTimeMillis()
                        recordingHeartbeatJob?.cancel()
                        recordingHeartbeatJob = lifecycleScope.launch {
                            while (isActive) {
                                delay(1000)
                                if (!activeRecordingStarted) break
                                val lastBeat = lastRecordTimeEventMs
                                val now = System.currentTimeMillis()
                                if (lastBeat > 0 && now - lastBeat > 3000 && !pendingStopRequested) {
                                    // No RECORD_TIME heartbeat for >3s while we think we're recording:
                                    // treat as a freeze and trigger the same stop/save path as the Stop button.
                                    recordingWasInterrupted = true
                                    pendingStopRequested = true
                                    binding.tvRecordingState.text = "Recording: INTERRUPTED"
                                    binding.btnStopRecording.performClick()
                                    break
                                }
                            }
                        }
                        binding.tvRecordingState.text = "Recording: ON"
                        binding.tvRecordingState.setBackgroundColor(0x2200C853.toInt())
                        UiSoundManager.playStartRecording()
                timeLimitExceededForCurrentRecording = false
                    }
                    CaptureEvent.CaptureStatus.RECORD_TIME -> {
                        if (event.recordTime > 0) {
                            lastRecordingDurationMs = event.recordTime
                            lastRecordTimeEventMs = System.currentTimeMillis()
                    if (!timeLimitExceededForCurrentRecording &&
                        lastRecordingDurationMs >= 15L * 60L * 1000L
                    ) {
                        timeLimitExceededForCurrentRecording = true
                        recordingWasInterrupted = true
                        UiSoundManager.playDisconnectWarningIfNotSuppressed()
                        toast("Recording reached 15 minutes and was stopped. Please let the camera cool down for at least 5 minutes before starting a new recording.")
                        binding.btnStopRecording.performClick()
                    }
                        }
                    }
                    CaptureEvent.CaptureStatus.FINISH -> {
                        recordingHeartbeatJob?.cancel()
                        recordingHeartbeatJob = null
                        lastRecordTimeEventMs = -1L
                        val cameraPath = event.capturedPaths?.firstOrNull()
                        if (pendingRecordingRowId != null) {
                            if (!cameraPath.isNullOrBlank()) {
                                attachCameraPathToPendingRow(cameraPath)
                            } else {
                                tryAttachLatestCameraFileToPendingRow()
                            }
                            persistLiveGpsTrack()
                            stopLiveGpsTracking()
                        } else if (activeRecordingStarted || pendingStopRequested) {
                            if (pendingStopRequested) {
                                lifecycleScope.launch {
                                    delay(250)
                                    if (pendingRecordingRowId == null) {
                                        val rowId = ensureMetadataRowForCurrentRecording(cameraPath)
                                        if (rowId != null) {
                                            pendingRecordingRowId = rowId
                                            recordingRowCreatedForInterruptedSession = true
                                        }
                                    }
                                    if (cameraPath.isNullOrBlank()) {
                                        tryAttachLatestCameraFileToPendingRow()
                                    }
                                    persistLiveGpsTrack()
                                    stopLiveGpsTracking()
                                }
                            } else {
                                createRecordingMetadata(event.capturedPaths)
                            }
                        }
                        activeRecordingStarted = false
                        pendingStopRequested = false
                        binding.tvRecordingState.text = if (recordingWasInterrupted) "Recording: INTERRUPTED" else "Recording: OFF"
                        binding.tvRecordingState.setBackgroundColor(
                            if (recordingWasInterrupted) 0x22F44336.toInt() else 0x22000000.toInt()
                        )
                        if (!recordingWasInterrupted) {
                            UiSoundManager.playStopRecording()
                        }
                        recordingWasInterrupted = false
                    }
                    CaptureEvent.CaptureStatus.ERROR -> {
                        recordingHeartbeatJob?.cancel()
                        recordingHeartbeatJob = null
                        lastRecordTimeEventMs = -1L
                        persistLiveGpsTrack()
                        stopLiveGpsTracking()
                        activeRecordingStarted = false
                        pendingStopRequested = false
                        pendingRecordingRowId = null
                        binding.tvRecordingState.text = "Recording: ERROR"
                        binding.tvRecordingState.setBackgroundColor(0x22F44336.toInt())
                    }
                    else -> Unit
                }
            }
            CaptureEvent.CameraWiFiDisconnectEvent -> {
                binding.cameraPlaceholder.visibility = View.VISIBLE
                binding.tvCameraStatus.text = "Camera: Disconnected"
                binding.tvCameraBattery.text = "Battery: --%"
                binding.tvCameraTemperature.text = "Temp: --"
                recordingHeartbeatJob?.cancel()
                recordingHeartbeatJob = null
                lastRecordTimeEventMs = -1L
                toast("Camera disconnected. If the camera's WiFi turned off, turn it on on the camera, then connect your phone to the camera WiFi in Settings.")
            }
            is BaseEvent.CameraStatusChangedEvent -> {
                val isPrimaryConnect = event.connectType == InstaCameraManager.CONNECT_TYPE_WIFI ||
                        event.connectType == InstaCameraManager.CONNECT_TYPE_USB
                if (!isPrimaryConnect) return
                if (event.enable) {
                    if (!wasPrimaryConnected) {
                        startReconnectRecoveryLoop()
                    }
                    // If we still have a pending interrupted recording when the user reconnects
                    // late (after our 150s wait window), try to resolve its camera file based
                    // on the latest media on the SD card.
                    tryResolveInterruptedRecordingOnReconnectIfNeeded()
                } else {
                    binding.cameraPlaceholder.visibility = View.VISIBLE
                    binding.tvCameraStatus.text = "Camera: Disconnected"
                    binding.tvCameraBattery.text = "Battery: --%"
                    binding.tvCameraTemperature.text = "Temp: --"
                    recordingHeartbeatJob?.cancel()
                    recordingHeartbeatJob = null
                    lastRecordTimeEventMs = -1L
                    toast("Camera disconnected. If the camera's WiFi turned off, turn it on on the camera, then connect your phone to the camera WiFi in Settings.")
                }
                wasPrimaryConnected = event.enable
            }
            is BaseEvent.CameraTemperatureChangedEvent -> {
                val levelName = event.tempLevel?.name ?: "UNKNOWN"
                val (label, color) = when (levelName) {
                    "NORMAL" -> "Temp: Normal" to 0xFF4CAF50.toInt()   // green
                    "HIGH" -> "Temp: High" to 0xFFFFC107.toInt()      // amber
                    "VERY_HIGH", "CRITICAL" -> "Temp: Critical" to 0xFFF44336.toInt() // red
                    else -> "Temp: $levelName" to 0xFFFFFFFF.toInt()
                }
                binding.tvCameraTemperature.text = label
                binding.tvCameraTemperature.setTextColor(color)
                if (activeRecordingStarted && levelName != "NORMAL") {
                    pendingStopRequested = true
                    binding.tvRecordingState.text = "Recording: INTERRUPTED"
                    toast("Camera overheating detected. Recording may stop automatically.")
                }
            }
            is BaseEvent.CameraBatteryUpdateEvent -> {
                val batteryText = "Battery: ${event.batteryLevel}%"
                val color = if (event.isCharging) {
                    0xFF4CAF50.toInt()   // always green while charging
                } else {
                    when {
                        event.batteryLevel >= 60 -> 0xFF4CAF50.toInt()   // green
                        event.batteryLevel >= 30 -> 0xFFFFC107.toInt()   // amber
                        else -> 0xFFF44336.toInt()                      // red
                    }
                }
                val chargingSuffix = if (event.isCharging) " (Charging)" else ""
                binding.tvCameraBattery.text = batteryText + chargingSuffix
                binding.tvCameraBattery.setTextColor(color)

                if (!event.isCharging && event.batteryLevel in 0..4) {
                    if (!batteryTooLowToRecord) {
                        batteryTooLowToRecord = true
                        if (activeRecordingStarted || instaCameraManager.isCameraWorking) {
                            UiSoundManager.playDisconnectWarningIfNotSuppressed()
                            toast("Camera battery below 5%. Recording will stop. Connect the camera to charger before recording again.")
                            binding.btnStopRecording.performClick()
                        } else {
                            UiSoundManager.playDisconnectWarningIfNotSuppressed()
                            toast("Camera battery below 5%. Connect the camera to charger before recording.")
                        }
                    }
                } else {
                    batteryTooLowToRecord = false
                }
            }
            is BaseEvent.CameraConnectErrorEvent -> {
                val code = event.errorCode
                lastCameraConnectErrorCode = code
                binding.tvCameraStatus.text = "Camera: Connection failed ($code)"
                binding.tvCameraStatus.setTextColor(0xFFF44336.toInt())
                val hint = if (code == -210) {
                    " If the camera is still recording, stop recording on the camera first, then try reconnecting."
                } else ""
                toast("Camera connection failed ($code).$hint")
            }
        }
        refreshStatus()
    }

    private fun switchToRecordNormal(modes: List<CaptureMode>) {
        val recordIndex = modes.indexOf(CaptureMode.RECORD_NORMAL)
        if (recordIndex >= 0) {
            viewModel.switchCaptureMode(recordIndex)
        }
    }

    private fun validateReadyToRecord(): Boolean {
        val cameraConnected = instaCameraManager.cameraConnectedType in arrayOf(
            InstaCameraManager.CONNECT_TYPE_WIFI,
            InstaCameraManager.CONNECT_TYPE_USB
        )
        if (!cameraConnected) {
            toast("Connect Insta360 camera first")
            return false
        }
        if (batteryTooLowToRecord) {
            UiSoundManager.playDisconnectWarningIfNotSuppressed()
            toast("Camera battery below 5%. Connect the camera to charger before recording.")
            return false
        }
        if (!sdHasSpaceForRecording) {
            UiSoundManager.playDisconnectWarningIfNotSuppressed()
            toast("Camera SD card is full. Free up space before recording again.")
            return false
        }
        if (!GpsUtils.isGpsEnabled()) {
            toast("Enable GPS before recording")
            return false
        }
        return true
    }

    private fun refreshStatus() {
        val cameraConnected = isPrimaryConnected()
        if (cameraConnected) {
            lastCameraConnectErrorCode = null
            binding.tvCameraStatus.text = "Camera: Connected"
            binding.tvCameraStatus.setTextColor(0xFF000000.toInt())
            binding.tvCameraStatus.setBackgroundColor(0x2200C853.toInt()) // light green
        } else {
            val code = lastCameraConnectErrorCode
            binding.tvCameraStatus.text = if (code != null) "Camera: Connection failed ($code)" else "Camera: Disconnected"
            binding.tvCameraStatus.setTextColor(0xFF000000.toInt())
            binding.tvCameraStatus.setBackgroundColor(0x22F44336.toInt()) // light red
        }
        val gpsOn = GpsUtils.isGpsEnabled()
        binding.tvGpsStatus.text = if (gpsOn) "GPS: ON" else "GPS: OFF"
        binding.tvGpsStatus.setBackgroundColor(if (gpsOn) 0x2200C853.toInt() else 0x22F44336.toInt())
        binding.cameraPlaceholder.visibility = if (cameraConnected) View.GONE else View.VISIBLE
        if (cameraConnected && binding.tvCameraTemperature.text == "Temp: --") {
            binding.tvCameraTemperature.text = "Temp: Normal"
            binding.tvCameraTemperature.setTextColor(0xFF4CAF50.toInt())
        }
    }

    private fun isPrimaryConnected(): Boolean {
        return instaCameraManager.cameraConnectedType in arrayOf(
            InstaCameraManager.CONNECT_TYPE_WIFI,
            InstaCameraManager.CONNECT_TYPE_USB
        )
    }

    private fun startReconnectRecoveryLoop() {
        if (reconnectRecoveryRunning) return
        reconnectJob?.cancel()
        reconnectJob = lifecycleScope.launch {
            reconnectRecoveryRunning = true
            try {
                delay(1200)
                repeat(14) {
                    if (!isPrimaryConnected()) { delay(700); return@repeat }
                    if (!viewModel.isCaptureReady()) {
                        runCatching { viewModel.initCapture() }
                        delay(2000)
                        return@repeat
                    }
                    runCatching { viewModel.recoverPreviewAfterReconnect() }
                    delay(800)
                    if (instaCameraManager.previewStatus == InstaCameraManager.PREVIEW_STATUS_OPENED) {
                        return@launch
                    }
                    delay(400)
                }
            } finally {
                reconnectRecoveryRunning = false
            }
        }
    }

    private fun createRecordingMetadata(capturedPaths: Array<String>?) {
        lifecycleScope.launch {
            val cameraPath = capturedPaths?.firstOrNull()
            val rowId = ensureMetadataRowForCurrentRecording(cameraPath)
            if (rowId != null) pendingRecordingRowId = rowId
            persistLiveGpsTrack()
            stopLiveGpsTracking()
        }
    }

    private suspend fun ensureMetadataRowForCurrentRecording(cameraPath: String? = null): Long? {
        val db = Survey360Database.get()
        val currentSurvey = survey ?: db.surveyDao().getById(surveyId)
        if (currentSurvey == null) {
            toast("Unable to map recording to survey")
            return null
        }
        val dao = db.recordingDao()
        val order = dao.countBySurvey(currentSurvey.id) + 1
        val fileName = "${currentSurvey.areaName}_${order.toString().padStart(3, '0')}.insv"
        val gps = latestGpsPoint?.let { it.latitude to it.longitude } ?: GpsUtils.getLastKnownLatLng()
        val pathToStore = cameraPath?.takeIf { it.isNotBlank() } ?: getPredictedCameraPath()
        val rowId = dao.insert(
            RecordingEntity(
                surveyId = currentSurvey.id,
                fileName = fileName,
                localPath = null,
                cameraPath = pathToStore,
                capturedAtEpochMs = System.currentTimeMillis(),
                latitude = gps?.first,
                longitude = gps?.second
            )
        )
        val cameraFileName = pathToStore?.substringAfterLast('/') ?: "unknown_camera_file"
        if (pathToStore.isNullOrBlank()) {
            toast("Saved: $fileName (camera file sync pending)")
        } else {
            toast("Saved: $fileName -> $cameraFileName")
        }
        return rowId
    }

    private fun attachCameraPathToPendingRow(cameraPath: String) {
        val rowId = pendingRecordingRowId ?: return
        lifecycleScope.launch {
            val dao = Survey360Database.get().recordingDao()
            val currentSurvey = survey ?: Survey360Database.get().surveyDao().getById(surveyId) ?: return@launch
            val recordings = dao.getBySurvey(currentSurvey.id)
            val pending = recordings.firstOrNull { it.id == rowId } ?: return@launch
            dao.update(pending.copy(cameraPath = cameraPath))
        }
    }

    private fun normalizeFileKey(url: String): String {
        val path = url.substringBefore('?').trim()
        val name = path.substringAfterLast('/').trim()
        return if (name.isNotEmpty()) name.lowercase() else path.lowercase()
    }

    private suspend fun snapshotCameraFilesBeforeRecordingSync() {
        withContext(Dispatchers.IO) {
            runCatching {
                instaCameraManager.allUrlList
                val works = WorkUtils.getAllCameraWorks()
                val allUrls = works.flatMap { it.urls?.toList().orEmpty() }
                cameraFilenamesBeforeRecording = allUrls
                    .map { normalizeFileKey(it) }
                    .toSet()
                var maxIndex = -1
                var dateForMax = ""
                for (url in allUrls) {
                    val name = url.substringAfterLast('/').substringBefore('?')
                    INSV_FILENAME.find(name)?.let { m ->
                        val date = m.groupValues[1]
                        val idx = m.groupValues[2].toIntOrNull() ?: -1
                        if (idx > maxIndex) {
                            maxIndex = idx
                            dateForMax = date
                        }
                    }
                }
                if (maxIndex >= 0 && dateForMax.isNotEmpty()) {
                    predictedNextFileDate = dateForMax
                    predictedNextFileIndex = maxIndex + 1
                } else {
                    predictedNextFileDate = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                    predictedNextFileIndex = 1
                }
            }.onFailure {
                cameraFilenamesBeforeRecording = emptySet()
                predictedNextFileDate = null
                predictedNextFileIndex = null
            }
        }
    }

    /** Predicted filename (time placeholder) for when SDK/SD fetch never gives a path. */
    private fun getPredictedCameraPath(): String? {
        val date = predictedNextFileDate ?: return null
        val idx = predictedNextFileIndex ?: return null
        return "VID_${date}_000000_00_${idx.toString().padStart(3, '0')}.insv"
    }

    /**
     * After an abrupt disconnect during recording: wait up to 150s for the user to reconnect.
     * When reconnected within this window, stop the camera if it is still recording, then try
     * to fetch the real filename from the camera; if that fails, the row already has the
     * predicted path.
     */
    private fun startInterruptReconnectWait() {
        if (pendingRecordingRowId == null) return
        interruptReconnectWaitJob?.cancel()
        interruptReconnectWaitJob = lifecycleScope.launch {
            val deadline = System.currentTimeMillis() + RECONNECT_WAIT_AFTER_INTERRUPT_MS
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(RECONNECT_POLL_INTERVAL_MS)
                if (pendingRecordingRowId == null) return@launch
                if (!isPrimaryConnected()) continue
                runOnUiThread { toast("Camera reconnected. Stopping recording and resolving file...") }
                viewModel.forceStopCurrentRecordingFromUi()
                delay(3000)
                if (pendingRecordingRowId == null) return@launch
                tryAttachLatestCameraFileToPendingRow()
                return@launch
            }
        }
    }

    /**
     * Handles the "very late reconnect" case after an interrupted recording:
     *
     * - Camera disconnected while recording; we created a row with a predicted path.
     * - User did NOT reconnect within our 150s window, so we could not stop the camera or
     *   fetch the filename at that time.
     * - User later stops recording manually on the camera, then reconnects to the app.
     *
     * When we see that reconnect, and the interrupt-wait job is no longer active, look at
     * the current media list and attach the latest file (by index) that was not present in
     * our pre-recording snapshot.
     */
    private fun tryResolveInterruptedRecordingOnReconnectIfNeeded() {
        // Only run if we're not already in the active 150s wait window.
        if (interruptReconnectWaitJob?.isActive == true) return
        val rowId = pendingRecordingRowId ?: return
        lifecycleScope.launch {
            val dao = Survey360Database.get().recordingDao()
            val currentSurvey = survey ?: Survey360Database.get().surveyDao().getById(surveyId) ?: return@launch
            val recordings = dao.getBySurvey(currentSurvey.id)
            val pending = recordings.firstOrNull { it.id == rowId } ?: return@launch
            val predicted = getPredictedCameraPath()
            // If we already have a non-predicted path, nothing to do.
            if (!pending.cameraPath.isNullOrBlank() && pending.cameraPath != predicted) return@launch

            val latestUrl = withContext(Dispatchers.IO) {
                runCatching {
                    instaCameraManager.allUrlList
                    val works = WorkUtils.getAllCameraWorks()
                    val allUrls = works.flatMap { it.urls?.toList().orEmpty() }
                    if (allUrls.isEmpty()) return@runCatching null
                    val knownNames = cameraFilenamesBeforeRecording
                    val candidates = if (knownNames.isNotEmpty()) {
                        allUrls.filter { normalizeFileKey(it) !in knownNames }
                            .ifEmpty { allUrls }
                    } else {
                        allUrls
                    }

                    var bestUrl: String? = null
                    var bestIndex = -1
                    for (url in candidates) {
                        val name = url.substringAfterLast('/').substringBefore('?')
                        val match = INSV_FILENAME.find(name)
                        val idx = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: -1
                        if (idx > bestIndex) {
                            bestIndex = idx
                            bestUrl = url
                        }
                    }
                    if (bestUrl != null) {
                        bestUrl
                    } else {
                        candidates.lastOrNull()
                    }
                }.getOrNull()
            }

            if (!latestUrl.isNullOrBlank()) {
                attachCameraPathToPendingRow(latestUrl)
                val cameraFileName = latestUrl.substringAfterLast('/')
                toast("Camera file resolved after reconnect: $cameraFileName")
            }
        }
    }

    /**
     * When the SDK does not provide the file path (e.g. after disconnect/reconnect stop),
     * poll the camera's media list for a NEW file (by normalized filename). Poll aggressively
     * at first so we resolve in a few seconds; total window ~20s, runs in background so user
     * can start a new recording without waiting.
     */
    private fun tryAttachLatestCameraFileToPendingRow() {
        val rowId = pendingRecordingRowId ?: return
        cameraFileResolverJob?.cancel()
        cameraFileResolverJob = lifecycleScope.launch {
            delay(2000)
            if (pendingRecordingRowId != rowId) return@launch

            val newPath = withContext(Dispatchers.IO) {
                try {
                    val connectedType = instaCameraManager.cameraConnectedType
                    if (connectedType != InstaCameraManager.CONNECT_TYPE_WIFI &&
                        connectedType != InstaCameraManager.CONNECT_TYPE_USB
                    ) {
                        return@withContext null
                    }

                    val knownNames = cameraFilenamesBeforeRecording
                    val targetDuration = lastRecordingDurationMs
                    var bestUrl: String? = null
                    var bestScore: Long = Long.MAX_VALUE

                    instaCameraManager.allUrlList

                    fun considerCandidate(url: String, durationMs: Long) {
                        // Skip if we already knew this file name before recording started.
                        if (knownNames.isNotEmpty() && normalizeFileKey(url) in knownNames) return
                        val score = if (targetDuration > 0 && durationMs > 0) {
                            abs(durationMs - targetDuration)
                        } else {
                            // If we don't know duration, treat it as a weak candidate.
                            Long.MAX_VALUE / 4
                        }
                        if (score < bestScore) {
                            bestScore = score
                            bestUrl = url
                        }
                    }

                    if (knownNames.isEmpty()) {
                        // No snapshot; poll a few times and pick the file whose duration is closest
                        // to what we observed during recording.
                        repeat(6) { i ->
                            if (i > 0) delay(500)
                            instaCameraManager.allUrlList
                            val works = WorkUtils.getAllCameraWorks()
                            works.forEach { work ->
                                val url = work.urls?.firstOrNull() ?: return@forEach
                                considerCandidate(url, work.durationInMs)
                            }
                        }
                    } else {
                        // We know the pre-recording filenames; poll aggressively and look for
                        // a new file whose duration matches our recording duration.
                        for (attempt in 0 until 30) {
                            if (attempt > 0) delay(if (attempt < 20) 400L else 1500L)
                            instaCameraManager.allUrlList
                            val works = WorkUtils.getAllCameraWorks()
                            works.forEach { work ->
                                val url = work.urls?.firstOrNull() ?: return@forEach
                                considerCandidate(url, work.durationInMs)
                            }
                        }
                    }
                    bestUrl
                } catch (_: Exception) {
                    null
                }
            }

            if (!newPath.isNullOrBlank() && pendingRecordingRowId == rowId) {
                attachCameraPathToPendingRow(newPath)
                val cameraFileName = newPath.substringAfterLast('/')
                toast("Camera file resolved: $cameraFileName")
            } else if (pendingRecordingRowId == rowId) {
                val predicted = getPredictedCameraPath()
                if (predicted != null) {
                    attachCameraPathToPendingRow(predicted)
                    toast("Camera file predicted: ${predicted.substringAfterLast('/')}")
                }
            }
        }
    }

    private fun startLiveGpsTracking() {
        liveGpsPoints.clear()
        latestGpsPoint = null
        binding.tvLiveGps.text = "Live GPS: waiting..."
        gpsTracker.start()
    }

    private fun stopLiveGpsTracking() {
        gpsTracker.stop()
    }

    private fun formatGps(value: Double): String = String.format(Locale.US, "%.6f", value)

    private fun persistLiveGpsTrack() {
        val recordingId = pendingRecordingRowId ?: return
        if (liveGpsPoints.isEmpty()) return
        val pointsToSave = liveGpsPoints.toList()
        liveGpsPoints.clear()
        lifecycleScope.launch {
            val gpsDao = Survey360Database.get().recordingGpsPointDao()
            gpsDao.insertAll(
                pointsToSave.map {
                    RecordingGpsPointEntity(
                        recordingId = recordingId,
                        latitude = it.latitude,
                        longitude = it.longitude,
                        capturedAtEpochMs = it.capturedAtEpochMs
                    )
                }
            )
        }
    }

    private fun displayPreviewStream() {
        binding.capturePlayerView.setPlayerViewListener(object : PlayerViewListener {
            override fun onFirstFrameRender() {
                binding.cameraPlaceholder.visibility = View.GONE
            }

            override fun onLoadingFinish() {
                instaCameraManager.setPipeline(binding.capturePlayerView.pipeline)
            }

            override fun onReleaseCameraPipeline() {
                instaCameraManager.setPipeline(null)
            }
        })
        binding.capturePlayerView.post {
            if (isFinishing || isDestroyed) return@post
            if (!isPrimaryConnected() || instaCameraManager.previewStatus != InstaCameraManager.PREVIEW_STATUS_OPENED) {
                binding.cameraPlaceholder.visibility = View.VISIBLE
                return@post
            }
            runCatching {
                binding.capturePlayerView.prepare(viewModel.getCaptureParams().apply {
                    width = binding.capturePlayerView.width
                    height = binding.capturePlayerView.height
                    if (Pref.getCaptureActivityPlaneStitch()) {
                        setScreenRatio(2, 1)
                    }
                })
                binding.capturePlayerView.play()
            }.onFailure {
                binding.cameraPlaceholder.visibility = View.VISIBLE
                toast("Preview recovery in progress...")
            }
            binding.capturePlayerView.keepScreenOn = true
        }
    }

    private fun replayPreview() {
        if (isFinishing || isDestroyed || !viewModel.supportPreview()) return
        if (!isPrimaryConnected() || instaCameraManager.previewStatus != InstaCameraManager.PREVIEW_STATUS_OPENED) return
        val now = System.currentTimeMillis()
        if (now - lastReplayTimeMs < 1200) return
        lastReplayTimeMs = now
        runCatching {
            binding.capturePlayerView.prepare(viewModel.getCaptureParams().apply {
                width = binding.capturePlayerView.width
                height = binding.capturePlayerView.height
            })
            binding.capturePlayerView.play()
        }.onFailure {
            binding.cameraPlaceholder.visibility = View.VISIBLE
        }
    }

    override fun onDestroy() {
        reconnectJob?.cancel()
        gpsTracker.stop()
        binding.capturePlayerView.destroy()
        super.onDestroy()
    }
}
