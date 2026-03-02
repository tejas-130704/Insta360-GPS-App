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
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.arashivision.sdkcamera.camera.model.CaptureMode
import com.arashivision.sdkmedia.player.listener.PlayerViewListener
import kotlinx.coroutines.launch
import java.util.Locale

class SurveyDashboardActivity : BaseActivity<ActivitySurveyDashboardBinding, CaptureViewModel>() {
    private var surveyId: Long = -1
    private var survey: SurveyEntity? = null
    private var activeRecordingStarted = false
    private var pendingStopRequested = false
    private var pendingStartAfterModeSwitch = false
    private var lastReplayTimeMs = 0L
    private var wasPrimaryConnected = false
    private var pendingRecordingRowId: Long? = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surveyId = intent.getLongExtra(SurveyListActivity.EXTRA_SURVEY_ID, -1)
        if (surveyId < 0) {
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) viewModel.closePreviewStream()
    }

    override fun initView() {
        binding.capturePlayerView.setLifecycle(lifecycle)
        viewModel.initCapture()
        lifecycleScope.launch {
            survey = Survey360Database.get().surveyDao().getById(surveyId)
            binding.tvSurveyName.text = survey?.areaName ?: "Unknown survey"
        }
    }

    override fun initListener() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnReconnectCamera.setOnClickListener {
            CameraReconnectHelper.showReconnectDialog(this) { msg ->
                toast(msg)
                refreshStatus()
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
                toast("Camera is still initializing. Please wait...")
                stopLiveGpsTracking()
                return@setOnClickListener
            }
            if (currentMode != CaptureMode.RECORD_NORMAL) {
                pendingStartAfterModeSwitch = true
                switchToRecordNormal(instaCameraManager.supportCaptureMode)
            } else {
                viewModel.startCapture()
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
                    }
                    EventStatus.FAILED -> {
                        toast("Unable to initialize camera preview")
                        binding.cameraPlaceholder.visibility = View.VISIBLE
                    }
                    else -> Unit
                }
            }
            is CaptureEvent.CameraPreviewStreamParamsChangedEvent -> {
                viewModel.cameraPreviewStreamParamsChanged(binding.capturePlayerView)
            }
            CaptureEvent.RestartPlayerViewEvent -> {
                if (!instaCameraManager.isCameraWorking) {
                    replayPreview()
                }
            }
            is CaptureEvent.RecordingInterruptedEvent -> {
                pendingStopRequested = true
                activeRecordingStarted = false
                binding.tvRecordingState.text = "Recording: INTERRUPTED"
                toast(event.message)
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
                    binding.capturePlayerView.setPreviewResolution(width, height, fps)
                }
            }
            is CaptureEvent.CameraCaptureEvent -> {
                when (event.status) {
                    CaptureEvent.CaptureStatus.WORKING -> {
                        activeRecordingStarted = true
                        pendingStopRequested = false
                        pendingRecordingRowId = null
                        binding.tvRecordingState.text = "Recording: ON"
                    }
                    CaptureEvent.CaptureStatus.FINISH -> {
                        val cameraPath = event.capturedPaths?.firstOrNull()
                        if (pendingRecordingRowId != null && !cameraPath.isNullOrBlank()) {
                            attachCameraPathToPendingRow(cameraPath)
                        } else if (activeRecordingStarted || pendingStopRequested) {
                            // Fallback path if STOPPING event/order is missed.
                            createRecordingMetadata(event.capturedPaths)
                        }
                        persistLiveGpsTrack()
                        stopLiveGpsTracking()
                        activeRecordingStarted = false
                        pendingStopRequested = false
                        binding.tvRecordingState.text = "Recording: OFF"
                    }
                    CaptureEvent.CaptureStatus.ERROR -> {
                        persistLiveGpsTrack()
                        stopLiveGpsTracking()
                        activeRecordingStarted = false
                        pendingStopRequested = false
                        pendingRecordingRowId = null
                        binding.tvRecordingState.text = "Recording: ERROR"
                    }
                    else -> Unit
                }
            }
            CaptureEvent.CameraWiFiDisconnectEvent -> {
                binding.cameraPlaceholder.visibility = View.VISIBLE
                binding.tvCameraStatus.text = "Camera: Disconnected"
            }
            is BaseEvent.CameraStatusChangedEvent -> {
                val isPrimaryConnect = event.connectType == InstaCameraManager.CONNECT_TYPE_WIFI ||
                        event.connectType == InstaCameraManager.CONNECT_TYPE_USB
                if (!isPrimaryConnect) return
                if (event.enable) {
                    if (!wasPrimaryConnected) {
                        viewModel.recoverPreviewAfterReconnect()
                    }
                } else {
                    binding.cameraPlaceholder.visibility = View.VISIBLE
                    binding.tvCameraStatus.text = "Camera: Disconnected"
                }
                wasPrimaryConnected = event.enable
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
        if (!GpsUtils.isGpsEnabled()) {
            toast("Enable GPS before recording")
            return false
        }
        return true
    }

    private fun refreshStatus() {
        val cameraConnected = instaCameraManager.cameraConnectedType in arrayOf(
            InstaCameraManager.CONNECT_TYPE_WIFI,
            InstaCameraManager.CONNECT_TYPE_USB
        )
        binding.tvCameraStatus.text = if (cameraConnected) "Camera: Connected" else "Camera: Disconnected"
        binding.tvGpsStatus.text = if (GpsUtils.isGpsEnabled()) "GPS: ON" else "GPS: OFF"
        binding.cameraPlaceholder.visibility = if (cameraConnected) View.GONE else View.VISIBLE
    }

    private fun createRecordingMetadata(capturedPaths: Array<String>?) {
        lifecycleScope.launch {
            val cameraPath = capturedPaths?.firstOrNull()
            val rowId = ensureMetadataRowForCurrentRecording(cameraPath)
            if (rowId != null) pendingRecordingRowId = rowId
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
        val rowId = dao.insert(
            RecordingEntity(
                surveyId = currentSurvey.id,
                fileName = fileName,
                localPath = null,
                cameraPath = cameraPath,
                capturedAtEpochMs = System.currentTimeMillis(),
                latitude = gps?.first,
                longitude = gps?.second
            )
        )
        val cameraFileName = cameraPath?.substringAfterLast('/') ?: "unknown_camera_file"
        toast("Saved: $fileName -> $cameraFileName")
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
            binding.capturePlayerView.prepare(viewModel.getCaptureParams().apply {
                width = binding.capturePlayerView.width
                height = binding.capturePlayerView.height
                if (Pref.getCaptureActivityPlaneStitch()) {
                    setScreenRatio(2, 1)
                }
            })
            binding.capturePlayerView.play()
            binding.capturePlayerView.keepScreenOn = true
        }
    }

    private fun replayPreview() {
        if (isFinishing || isDestroyed || !viewModel.supportPreview()) return
        val now = System.currentTimeMillis()
        // Frequent stream-restart events can cause visible flicker on unstable WiFi.
        if (now - lastReplayTimeMs < 1200) return
        lastReplayTimeMs = now
        binding.capturePlayerView.prepare(viewModel.getCaptureParams().apply {
            width = binding.capturePlayerView.width
            height = binding.capturePlayerView.height
        })
        binding.capturePlayerView.play()
    }

    override fun onDestroy() {
        gpsTracker.stop()
        binding.capturePlayerView.destroy()
        super.onDestroy()
    }
}
