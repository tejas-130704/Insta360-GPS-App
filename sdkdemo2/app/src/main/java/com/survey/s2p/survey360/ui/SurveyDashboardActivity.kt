package com.survey.s2p.survey360.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import com.survey.s2p.BuildConfig
import com.arashivision.sdkcamera.camera.preview.GyroData
import com.survey.s2p.base.BaseActivity
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus
import com.survey.s2p.databinding.ActivitySurveyDashboardBinding
import com.survey.s2p.ext.instaCameraManager
import com.survey.s2p.pref.Pref
import com.survey.s2p.survey360.core.CameraReconnectHelper
import com.survey.s2p.survey360.core.CameraImuTracker
import com.survey.s2p.survey360.core.FilterDebugSettings
import com.survey.s2p.survey360.core.GpsKalman
import com.survey.s2p.survey360.core.GpsLockState
import com.survey.s2p.survey360.core.GpsPointSample
import com.survey.s2p.survey360.core.GpsStatusInfo
import com.survey.s2p.survey360.core.GpsUtils
import com.survey.s2p.survey360.core.ImuKalmanFilter
import com.survey.s2p.survey360.core.ImuSample
import com.survey.s2p.survey360.core.ImuSensorType
import com.survey.s2p.survey360.core.ImuSource
import com.survey.s2p.survey360.core.LiveGpsTracker
import com.survey.s2p.survey360.core.PhoneImuTracker
import com.survey.s2p.survey360.data.RecordingEntity
import com.survey.s2p.survey360.data.RecordingGpsPointEntity
import com.survey.s2p.survey360.data.RecordingGpsPointRawEntity
import com.survey.s2p.survey360.data.RecordingImuSampleEntity
import com.survey.s2p.survey360.data.Survey360Database
import com.survey.s2p.survey360.data.SurveyEntity
import com.survey.s2p.ui.capture.CaptureEvent
import com.survey.s2p.ui.capture.CaptureViewModel
import com.survey.s2p.survey360.core.UiSoundManager
import com.survey.s2p.util.NetworkManager
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.arashivision.sdkcamera.camera.model.CaptureMode
import com.arashivision.sdkmedia.player.listener.PlayerViewListener
import com.arashivision.sdkmedia.work.WorkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

import androidx.lifecycle.ViewModelProvider

class SurveyDashboardActivity : BaseActivity<ActivitySurveyDashboardBinding, CaptureViewModel>() {
    override fun createViewBinding(): ActivitySurveyDashboardBinding =
        ActivitySurveyDashboardBinding.inflate(layoutInflater)

    override fun createActivityViewModel(): CaptureViewModel =
        ViewModelProvider(this)[CaptureViewModel::class.java]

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
    private var isConnectingWifiCamera = false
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
    /** Unfiltered GPS samples from the OS (before OnlineGpsFilter). */
    private val liveGpsPointsRaw: MutableList<GpsPointSample> = mutableListOf()
    private val liveImuSamples: MutableList<ImuSample> = mutableListOf()
    private val lastImuEmitAtEpochMsByStream: MutableMap<String, Long> = mutableMapOf()
    private var latestGpsPoint: GpsPointSample? = null
    private var isGpsLocked = false
    private var currentGpsStatus: GpsStatusInfo? = null
    private val gpsKalman = GpsKalman(sigmaA = 1.0, gate = 9.21)
    private val imuFilter = ImuKalmanFilter()
    private var recordingDistanceMeters = 0.0
    private var lastDistancePoint: GpsPointSample? = null
    private var recordingStartedAtEpochMs: Long = 0L
    private var recordingElapsedMs: Long = 0L
    private var cameraGyroBaseCameraTsMs: Long? = null
    private var cameraGyroBaseEpochMs: Long? = null
    private var recordingStatsJob: Job? = null
    private val phoneImuTracker by lazy {
        PhoneImuTracker { sample ->
            handleImuSample(sample)
        }
    }
    private val cameraImuTracker by lazy {
        CameraImuTracker { sample ->
            handleImuSample(sample)
        }
    }
    private val gpsTracker by lazy {
        LiveGpsTracker(
            onPoint = ::handleIncomingGpsPoint,
            onStatusChanged = ::handleGpsStatusChange
        )
    }

    private fun handleGpsStatusChange(status: GpsStatusInfo) {
        currentGpsStatus = status
        isGpsLocked = (status.state == GpsLockState.LOCKED)
        runOnUiThread {
            when (status.state) {
                GpsLockState.DISABLED -> {
                    binding.tvGpsStatus.text = "GPS: OFF"
                    binding.tvGpsStatus.setTextColor(0xFF000000.toInt())
                    binding.tvGpsStatus.setBackgroundColor(0x22F44336.toInt()) // light red
                    if (!activeRecordingStarted) {
                        binding.tvLiveGps.text = "Live GPS: Disabled in settings"
                    }
                }
                GpsLockState.SEARCHING -> {
                    binding.tvGpsStatus.text = "GPS: Searching..."
                    binding.tvGpsStatus.setTextColor(0xFF000000.toInt())
                    binding.tvGpsStatus.setBackgroundColor(0x22FFC107.toInt()) // yellow
                    if (!activeRecordingStarted) {
                        binding.tvLiveGps.text = "Live GPS: Searching for satellites..."
                    }
                }
                GpsLockState.INITIALIZING -> {
                    val acc = status.accuracyMeters.takeIf { it < 999f }?.toInt()
                    val accStr = if (acc != null) " (±${acc}m)" else ""
                    binding.tvGpsStatus.text = "GPS: Initializing$accStr"
                    binding.tvGpsStatus.setTextColor(0xFF000000.toInt())
                    binding.tvGpsStatus.setBackgroundColor(0x22FF9800.toInt()) // orange
                    if (!activeRecordingStarted) {
                        binding.tvLiveGps.text = "Live GPS: Initializing$accStr (needs ≤15m)"
                    }
                }
                GpsLockState.LOCKED -> {
                    val acc = status.accuracyMeters.takeIf { it < 999f }?.toInt()
                    val accStr = if (acc != null) " (±${acc}m)" else ""
                    binding.tvGpsStatus.text = "GPS: Locked$accStr"
                    binding.tvGpsStatus.setTextColor(0xFF000000.toInt())
                    binding.tvGpsStatus.setBackgroundColor(0x2200C853.toInt()) // green
                }
            }
        }
    }

    private fun handleIncomingGpsPoint(point: GpsPointSample) {
        latestGpsPoint = point
        val acc = point.accuracyMeters.takeIf { it in 0.001f..998f }?.toInt()
        val accStr = if (acc != null) " (±${acc}m)" else ""

        runOnUiThread {
            if (!activeRecordingStarted) {
                if (isGpsLocked) {
                    binding.tvLiveGps.text = "Live GPS: ${formatGps(point.latitude)}, ${formatGps(point.longitude)}$accStr"
                } else {
                    binding.tvLiveGps.text = "Live GPS: Initializing$accStr (needs ≤15m)"
                }
            }
        }

        if (!activeRecordingStarted) return

        liveGpsPointsRaw.add(point)

        val filteredCoords = if (FilterDebugSettings.gpsFilterEnabled) {
            val kalmanResult = gpsKalman.process(point.latitude, point.longitude, point.accuracyMeters, point.capturedAtEpochMs)
            if (kalmanResult == null) {
                FilterDebugSettings.incGpsRejected()
                // Do not drop point even if Kalman innovation gate flags a spike; record raw fix
                point.latitude to point.longitude
            } else {
                FilterDebugSettings.incGpsAccepted()
                kalmanResult
            }
        } else {
            point.latitude to point.longitude
        }

        val filteredPoint = point.copy(latitude = filteredCoords.first, longitude = filteredCoords.second)
        liveGpsPoints.add(filteredPoint)
        updateRecordingDistance(filteredPoint)
        runOnUiThread {
            binding.tvLiveGps.text = "Live GPS: ${formatGps(filteredPoint.latitude)}, ${formatGps(filteredPoint.longitude)}$accStr"
            binding.tvRecordingDistance.text = "Distance: ${formatDistanceMeters(recordingDistanceMeters)}"
        }
    }

    private companion object {
        /** Insta360: VID_yyyyMMdd_HHmmss_00_XXX.insv */
        private val INSV_FILENAME = Regex("""VID_(\d{8})_\d{6}_00_(\d+)\.insv""", RegexOption.IGNORE_CASE)
        /** Wait up to 150s after interrupt for user to reconnect; then try to fetch filename from camera. */
        private const val RECONNECT_WAIT_AFTER_INTERRUPT_MS = 150_000L
        private const val RECONNECT_POLL_INTERVAL_MS = 2_000L
        private const val IMU_MAX_HZ = 50
        private const val IMU_MIN_INTERVAL_MS = 1000L / IMU_MAX_HZ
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
        if (GpsUtils.hasLocationPermission() && GpsUtils.isGpsEnabled()) {
            gpsTracker.start()
        }
        if (isPrimaryConnected()) {
            if (instaCameraManager.previewStatus != InstaCameraManager.PREVIEW_STATUS_OPENED) {
                startReconnectRecoveryLoop()
            }
        } else {
            checkAutoConnectWifi()
        }
    }

    override fun onStop() {
        super.onStop()
        NetworkManager.onWifiAvailableListener = null
        if (!activeRecordingStarted) {
            gpsTracker.stop()
        }
        if (isFinishing) viewModel.closePreviewStream()
    }

    override fun initView() {
        binding.capturePlayerView.setLifecycle(lifecycle)
        maybeEnableFilterDebugEntry()
        viewModel.setOnCameraGyroDataListener(::onCameraGyroData)
        // Use area name passed from the list immediately so we never show "Unknown survey"
        surveyAreaNameFromList?.let { binding.tvSurveyName.text = it }
        binding.tvLiveGps.text = "Live GPS: Acquiring satellite lock..."
        if (GpsUtils.hasLocationPermission() && GpsUtils.isGpsEnabled()) {
            gpsTracker.start()
        } else if (!GpsUtils.hasLocationPermission()) {
            checkPermissions()
        }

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
            checkAutoConnectWifi()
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
        binding.tvGpsStatus.setOnClickListener {
            if (!GpsUtils.hasLocationPermission()) {
                checkPermissions()
            } else if (!GpsUtils.isGpsEnabled()) {
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                toast("Please turn on Device Location")
            } else {
                toast("GPS is active and connected")
            }
        }
        NetworkManager.onWifiAvailableListener = {
            lifecycleScope.launch(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed && !isPrimaryConnected()) {
                    checkAutoConnectWifi()
                }
            }
        }
        binding.btnReconnectCamera.setOnClickListener {
            CameraReconnectHelper.showReconnectDialog(this) { msg ->
                toast(msg)
                refreshStatus()
                if (msg.startsWith("Reconnecting camera") || msg.contains("Connecting")) {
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
                        startRecordingStatsTicker()
                timeLimitExceededForCurrentRecording = false
                    }
                    CaptureEvent.CaptureStatus.RECORD_TIME -> {
                        if (event.recordTime > 0) {
                            lastRecordingDurationMs = event.recordTime
                            recordingElapsedMs = event.recordTime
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
                        stopRecordingStatsTicker(resetDisplay = true)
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
                        stopRecordingStatsTicker(resetDisplay = true)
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
        if (!GpsUtils.hasLocationPermission()) {
            checkPermissions()
            toast("Grant location permission to record GPS")
            return false
        }
        if (!GpsUtils.isGpsEnabled()) {
            toast("Enable GPS before recording")
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            return false
        }
        return true
    }

    private fun checkPermissions() {
        val req = XXPermissions.with(this)
            .permission(Permission.ACCESS_FINE_LOCATION, Permission.ACCESS_COARSE_LOCATION)
        req.request { _, allGranted ->
            refreshStatus()
            if (allGranted && GpsUtils.isGpsEnabled()) {
                gpsTracker.start()
            }
        }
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
        val gpsOn = GpsUtils.isGpsEnabled() && GpsUtils.hasLocationPermission()
        if (!gpsOn) {
            binding.tvGpsStatus.text = "GPS: OFF"
            binding.tvGpsStatus.setTextColor(0xFF000000.toInt())
            binding.tvGpsStatus.setBackgroundColor(0x22F44336.toInt())
        } else if (currentGpsStatus != null) {
            handleGpsStatusChange(currentGpsStatus!!)
        } else {
            binding.tvGpsStatus.text = "GPS: Searching..."
            binding.tvGpsStatus.setTextColor(0xFF000000.toInt())
            binding.tvGpsStatus.setBackgroundColor(0x22FFC107.toInt())
        }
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

    private fun checkAutoConnectWifi() {
        if (isPrimaryConnected() || isConnectingWifiCamera) return
        val wifiNet = NetworkManager.cameraNet
        if (wifiNet != null) {
            isConnectingWifiCamera = true
            binding.tvCameraStatus.text = "Camera: Connecting via Wi-Fi..."
            binding.tvCameraStatus.setTextColor(0xFF000000.toInt())
            binding.tvCameraStatus.setBackgroundColor(0x22FFC107.toInt())
            NetworkManager.bindCameraNetwork()
            instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_WIFI)
            startReconnectRecoveryLoop()
            binding.capturePlayerView.postDelayed({
                isConnectingWifiCamera = false
            }, 5000)
        }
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
        liveGpsPointsRaw.clear()
        synchronized(liveImuSamples) {
            liveImuSamples.clear()
            lastImuEmitAtEpochMsByStream.clear()
        }
        latestGpsPoint = null
        lastDistancePoint = null
        recordingDistanceMeters = 0.0
        recordingElapsedMs = 0L
        recordingStartedAtEpochMs = System.currentTimeMillis()
        cameraGyroBaseCameraTsMs = null
        cameraGyroBaseEpochMs = null
        gpsKalman.reset()
        imuFilter.reset()
        FilterDebugSettings.resetCounters()
        if (latestGpsPoint != null) {
            val acc = latestGpsPoint?.accuracyMeters?.takeIf { it < 999f }?.toInt()
            val accStr = if (acc != null) " (±${acc}m)" else ""
            binding.tvLiveGps.text = "Live GPS: ${formatGps(latestGpsPoint!!.latitude)}, ${formatGps(latestGpsPoint!!.longitude)}$accStr"
        } else {
            binding.tvLiveGps.text = "Live GPS: Waiting for GPS fix..."
        }
        binding.tvRecordingTime.text = "Time: 00:00"
        binding.tvRecordingDistance.text = "Distance: 0.0 m"
        gpsTracker.start()
        phoneImuTracker.start()
        cameraImuTracker.start()
    }

    private fun stopLiveGpsTracking() {
        phoneImuTracker.stop()
        cameraImuTracker.stop()
        if (!activeRecordingStarted) {
            stopRecordingStatsTicker(resetDisplay = true)
        }
    }

    private fun formatGps(value: Double): String = String.format(Locale.US, "%.6f", value)

    private fun formatDistanceMeters(meters: Double): String {
        return if (meters >= 500.0) {
            String.format(Locale.US, "%.2f km", meters / 1000.0)
        } else {
            String.format(Locale.US, "%.1f m", meters)
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    private fun maybeEnableFilterDebugEntry() {
        if (!BuildConfig.ENABLE_FILTER_DEBUG_PANEL) return
        binding.tvLiveGps.setOnLongClickListener {
            val intent = Intent("com.survey.s2p.survey360.action.FILTER_DEBUG")
            intent.setPackage(packageName)
            runCatching { startActivity(intent) }
            true
        }
    }

    private fun handleImuSample(sample: ImuSample) {
        val streamKey = "${sample.source.name}:${sample.sensorType.name}"
        val acceptedByRate = synchronized(liveImuSamples) {
            val lastTs = lastImuEmitAtEpochMsByStream[streamKey]
            if (lastTs != null && sample.capturedAtEpochMs - lastTs < IMU_MIN_INTERVAL_MS) {
                false
            } else {
                lastImuEmitAtEpochMsByStream[streamKey] = sample.capturedAtEpochMs
                true
            }
        }
        if (!acceptedByRate) {
            FilterDebugSettings.incImuRejected()
            return
        }
        val accepted = if (FilterDebugSettings.imuFilterEnabled) {
            imuFilter.filter(sample)
        } else {
            sample
        }
        FilterDebugSettings.incImuAccepted()
        synchronized(liveImuSamples) {
            liveImuSamples.add(accepted)
        }
    }

    private fun onCameraGyroData(data: List<GyroData>) {
        if (data.isEmpty()) return
        for (item in data) {
            val ts = normalizeCameraGyroTimestamp(item.timestamp)
            cameraImuTracker.onCameraSample(item.gx, item.gy, item.gz, ts)
            handleImuSample(
                ImuSample(
                    source = ImuSource.CAMERA,
                    sensorType = ImuSensorType.ACCELEROMETER,
                    x = item.ax,
                    y = item.ay,
                    z = item.az,
                    capturedAtEpochMs = ts
                )
            )
        }
    }

    private fun normalizeCameraGyroTimestamp(raw: Long): Long {
        val now = System.currentTimeMillis()
        if (raw <= 0L) return now

        // If SDK already gives epoch-like timestamp, keep it.
        if (raw in (now - 365L * 24L * 60L * 60L * 1000L)..(now + 24L * 60L * 60L * 1000L)) {
            return raw
        }

        // SDK docs indicate timestamp is time after camera startup. Normalize to milliseconds.
        var cameraRelativeMs = raw
        if (cameraRelativeMs > 10_000_000_000_000L) {
            cameraRelativeMs /= 1_000_000L // ns -> ms
        } else if (cameraRelativeMs > 10_000_000_000L) {
            cameraRelativeMs /= 1_000L // us -> ms
        }

        val baseCam = cameraGyroBaseCameraTsMs
        val baseEpoch = cameraGyroBaseEpochMs
        if (baseCam == null || baseEpoch == null) {
            cameraGyroBaseCameraTsMs = cameraRelativeMs
            cameraGyroBaseEpochMs = now
            return now
        }
        return baseEpoch + (cameraRelativeMs - baseCam)
    }
    private fun startRecordingStatsTicker() {
        recordingStatsJob?.cancel()
        recordingStatsJob = lifecycleScope.launch {
            while (isActive && activeRecordingStarted) {
                val elapsed = if (recordingElapsedMs > 0L) {
                    recordingElapsedMs
                } else {
                    System.currentTimeMillis() - recordingStartedAtEpochMs
                }
                binding.tvRecordingTime.text = "Time: ${formatDuration(elapsed)}"
                if (liveGpsPoints.isEmpty()) {
                    binding.tvRecordingDistance.text = "Distance: 0.0 m (GPS acquiring...)"
                } else {
                    binding.tvRecordingDistance.text = "Distance: ${formatDistanceMeters(recordingDistanceMeters)}"
                }
                delay(1000L)
            }
        }
    }

    private fun stopRecordingStatsTicker(resetDisplay: Boolean) {
        recordingStatsJob?.cancel()
        recordingStatsJob = null
        if (resetDisplay) {
            binding.tvRecordingTime.text = "Time: 00:00"
            binding.tvRecordingDistance.text = "Distance: 0.0 m"
        }
    }

    private fun updateRecordingDistance(point: GpsPointSample) {
        val prev = lastDistancePoint
        if (prev != null) {
            val delta = haversineMeters(prev.latitude, prev.longitude, point.latitude, point.longitude)
            // Skip jitter steps below 0.5 * accuracy, and require delta <= 50m to reject outlier jumps
            val minMove = kotlin.math.max(0.5, (point.accuracyMeters * 0.5).toDouble())
            if (delta >= minMove && delta <= 50.0) {
                recordingDistanceMeters += delta
                lastDistancePoint = point
            }
        } else {
            lastDistancePoint = point
        }
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dPhi / 2.0) * kotlin.math.sin(dPhi / 2.0) +
            kotlin.math.cos(phi1) * kotlin.math.cos(phi2) *
            kotlin.math.sin(dLambda / 2.0) * kotlin.math.sin(dLambda / 2.0)
        return 2.0 * 6371000.0 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1.0 - a))
    }

    private fun persistLiveGpsTrack() {
        val recordingId = pendingRecordingRowId ?: return
        val pointsToSave = liveGpsPoints.toList()
        val rawPointsToSave = liveGpsPointsRaw.toList()
        val imuToSave = synchronized(liveImuSamples) { liveImuSamples.toList() }
        liveGpsPoints.clear()
        liveGpsPointsRaw.clear()
        synchronized(liveImuSamples) {
            liveImuSamples.clear()
        }
        if (pointsToSave.isEmpty() && rawPointsToSave.isEmpty() && imuToSave.isEmpty()) return
        lifecycleScope.launch {
            val gpsDao = Survey360Database.get().recordingGpsPointDao()
            val gpsRawDao = Survey360Database.get().recordingGpsPointRawDao()
            val imuDao = Survey360Database.get().recordingImuSampleDao()
            if (pointsToSave.isNotEmpty()) {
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
            if (rawPointsToSave.isNotEmpty()) {
                gpsRawDao.insertAll(
                    rawPointsToSave.map {
                        RecordingGpsPointRawEntity(
                            recordingId = recordingId,
                            latitude = it.latitude,
                            longitude = it.longitude,
                            capturedAtEpochMs = it.capturedAtEpochMs
                        )
                    }
                )
            }
            if (imuToSave.isNotEmpty()) {
                imuDao.insertAll(
                    imuToSave.map {
                        RecordingImuSampleEntity(
                            recordingId = recordingId,
                            source = it.source.name,
                            sensorType = it.sensorType.name,
                            x = it.x,
                            y = it.y,
                            z = it.z,
                            capturedAtEpochMs = it.capturedAtEpochMs
                        )
                    }
                )
            }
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
        recordingStatsJob?.cancel()
        viewModel.setOnCameraGyroDataListener(null)
        gpsTracker.stop()
        phoneImuTracker.stop()
        cameraImuTracker.stop()
        binding.capturePlayerView.destroy()
        super.onDestroy()
    }
}
