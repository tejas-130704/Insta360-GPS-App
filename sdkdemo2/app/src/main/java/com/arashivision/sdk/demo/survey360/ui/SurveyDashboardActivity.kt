package com.arashivision.sdk.demo.survey360.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.arashivision.sdk.demo.base.BaseActivity
import com.arashivision.sdk.demo.base.BaseEvent
import com.arashivision.sdk.demo.base.EventStatus
import com.arashivision.sdk.demo.databinding.ActivitySurveyDashboardBinding
import com.arashivision.sdk.demo.ext.instaCameraManager
import com.arashivision.sdk.demo.pref.Pref
import com.arashivision.sdk.demo.survey360.core.GpsUtils
import com.arashivision.sdk.demo.survey360.data.RecordingEntity
import com.arashivision.sdk.demo.survey360.data.Survey360Database
import com.arashivision.sdk.demo.survey360.data.SurveyEntity
import com.arashivision.sdk.demo.ui.capture.CaptureEvent
import com.arashivision.sdk.demo.ui.capture.CaptureViewModel
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.arashivision.sdkcamera.camera.model.CaptureMode
import com.arashivision.sdkmedia.player.listener.PlayerViewListener
import kotlinx.coroutines.launch

class SurveyDashboardActivity : BaseActivity<ActivitySurveyDashboardBinding, CaptureViewModel>() {
    private var surveyId: Long = -1
    private var survey: SurveyEntity? = null
    private var activeRecordingStarted = false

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
        binding.btnStartRecording.setOnClickListener {
            if (!validateReadyToRecord()) return@setOnClickListener
            if (!instaCameraManager.isCameraWorking) {
                viewModel.startCapture()
            } else {
                toast("Recording already in progress")
            }
        }
        binding.btnStopRecording.setOnClickListener {
            if (instaCameraManager.isCameraWorking) {
                viewModel.startCapture()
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
            is CaptureEvent.CameraCaptureEvent -> {
                when (event.status) {
                    CaptureEvent.CaptureStatus.WORKING -> {
                        activeRecordingStarted = true
                        binding.tvRecordingState.text = "Recording: ON"
                    }
                    CaptureEvent.CaptureStatus.FINISH -> {
                        if (activeRecordingStarted) {
                            activeRecordingStarted = false
                            binding.tvRecordingState.text = "Recording: OFF"
                            createRecordingMetadata()
                        }
                    }
                    CaptureEvent.CaptureStatus.ERROR -> {
                        activeRecordingStarted = false
                        binding.tvRecordingState.text = "Recording: ERROR"
                    }
                    else -> Unit
                }
            }
            CaptureEvent.CameraWiFiDisconnectEvent -> {
                binding.cameraPlaceholder.visibility = View.VISIBLE
                binding.tvCameraStatus.text = "Camera: Disconnected"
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

    private fun createRecordingMetadata() {
        val currentSurvey = survey ?: return
        lifecycleScope.launch {
            val dao = Survey360Database.get().recordingDao()
            val order = dao.countBySurvey(currentSurvey.id) + 1
            val fileName = "${currentSurvey.areaName}_${order.toString().padStart(3, '0')}.insv"
            dao.insert(
                RecordingEntity(
                    surveyId = currentSurvey.id,
                    fileName = fileName,
                    localPath = null,
                    cameraPath = null,
                    capturedAtEpochMs = System.currentTimeMillis()
                )
            )
            toast("Saved recording metadata: $fileName")
        }
    }

    private fun displayPreviewStream() {
        binding.capturePlayerView.setPlayerViewListener(object : PlayerViewListener {
            override fun onFirstFrameRender() = Unit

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

    override fun onDestroy() {
        binding.capturePlayerView.destroy()
        super.onDestroy()
    }
}
