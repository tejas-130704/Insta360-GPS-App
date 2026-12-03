package com.survey.s2p.survey360.ui

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.survey.s2p.base.BaseActivity
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.databinding.ActivityRecordingManagementBinding
import com.survey.s2p.survey360.core.ConnectivityUtils
import com.survey.s2p.survey360.core.SessionManager
import com.survey.s2p.survey360.data.RecordingEntity
import com.survey.s2p.survey360.data.Survey360Database
import com.survey.s2p.survey360.network.NetworkModule
import com.survey.s2p.survey360.core.UiSoundManager
import com.google.gson.Gson
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import androidx.lifecycle.ViewModelProvider

class RecordingManagementActivity : BaseActivity<ActivityRecordingManagementBinding, com.survey.s2p.base.BaseViewModel>() {
    override fun createViewBinding(): ActivityRecordingManagementBinding =
        ActivityRecordingManagementBinding.inflate(layoutInflater)

    override fun createActivityViewModel(): com.survey.s2p.base.BaseViewModel =
        ViewModelProvider(this)[com.survey.s2p.base.BaseViewModel::class.java]

    private var surveyId: Long = -1
    private val uploadingRecordingIds = mutableSetOf<Long>()
    private val adapter = RecordingAdapter(
        onUploadClicked = { uploadRecording(it) },
        onDeleteClicked = { deleteRecording(it) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surveyId = intent.getLongExtra(SurveyListActivity.EXTRA_SURVEY_ID, -1)
        if (surveyId < 0) finish()
    }

    override fun initView() {
        binding.rvRecordings.layoutManager = LinearLayoutManager(this)
        binding.rvRecordings.adapter = adapter
        updateNetworkHint()
        refreshRecordings()
    }

    override fun onResume() {
        super.onResume()
        updateNetworkHint()
        refreshRecordings()
    }

    override fun onEvent(event: BaseEvent) {
        super.onEvent(event)
        updateNetworkHint()
    }

    private fun updateNetworkHint() {
        val cameraConnected = com.survey.s2p.ext.instaCameraManager.cameraConnectedType in arrayOf(
            com.arashivision.sdkcamera.camera.InstaCameraManager.CONNECT_TYPE_WIFI,
            com.arashivision.sdkcamera.camera.InstaCameraManager.CONNECT_TYPE_USB
        )
        val online = ConnectivityUtils.isInternetAvailable()
        val label = when {
            cameraConnected -> "OFFLINE"
            online -> "ONLINE"
            else -> "OFFLINE"
        }
        binding.tvNetworkHint.text = label
    }

    private fun refreshRecordings() {
        lifecycleScope.launch {
            val list = Survey360Database.get().recordingDao().getBySurvey(surveyId)
            adapter.submit(list, uploadingRecordingIds)
            binding.tvEmpty.visibility = if (list.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        }
    }

    private fun deleteRecording(recording: RecordingEntity) {
        lifecycleScope.launch {
            Survey360Database.get().recordingDao().deleteById(recording.id)
            refreshRecordings()
        }
    }

    private fun uploadRecording(recording: RecordingEntity) {
        lifecycleScope.launch {
            if (uploadingRecordingIds.contains(recording.id)) return@launch
            val cameraConnected = com.survey.s2p.ext.instaCameraManager.cameraConnectedType in arrayOf(
                com.arashivision.sdkcamera.camera.InstaCameraManager.CONNECT_TYPE_WIFI,
                com.arashivision.sdkcamera.camera.InstaCameraManager.CONNECT_TYPE_USB
            )
            if (cameraConnected) {
                UiSoundManager.playDisconnectWarningIfNotSuppressed()
                androidx.appcompat.app.AlertDialog.Builder(this@RecordingManagementActivity)
                    .setTitle("Camera connected")
                    .setMessage("To upload recordings, disconnect the camera and ensure internet connectivity is available, or upload later.")
                    .setPositiveButton("Disconnect & upload") { _, _ ->
                        com.survey.s2p.ext.instaCameraManager.closeCamera()
                        updateNetworkHint()
                        // After disconnect, re-check internet and proceed if available.
                        if (!ConnectivityUtils.isInternetAvailable()) {
                            toast("No internet available for upload")
                        } else {
                            uploadRecording(recording)
                        }
                    }
                    .setNegativeButton("Upload later", null)
                    .show()
                return@launch
            }
            if (!ConnectivityUtils.isInternetAvailable()) {
                toast("No internet available for upload")
                return@launch
            }
            val survey = Survey360Database.get().surveyDao().getById(surveyId) ?: run {
                toast("Survey not found")
                return@launch
            }
            uploadingRecordingIds.add(recording.id)
            refreshRecordings()
            try {
            val capturedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(Date(recording.capturedAtEpochMs))
            val gpsPoints = Survey360Database.get().recordingGpsPointDao().getByRecording(recording.id)
            val gpsRawPoints = Survey360Database.get().recordingGpsPointRawDao().getByRecording(recording.id)
            val gpsTrackJsonBody = Gson().toJson(
                gpsPoints.map {
                    mapOf(
                        "latitude" to it.latitude,
                        "longitude" to it.longitude,
                        "capturedAtEpochMs" to it.capturedAtEpochMs
                    )
                }
            ).toRequestBody("text/plain".toMediaTypeOrNull())
            val gpsTrackRawJsonBody = if (gpsRawPoints.isNotEmpty()) {
                Gson().toJson(
                    gpsRawPoints.map {
                        mapOf(
                            "latitude" to it.latitude,
                            "longitude" to it.longitude,
                            "capturedAtEpochMs" to it.capturedAtEpochMs
                        )
                    }
                ).toRequestBody("text/plain".toMediaTypeOrNull())
            } else {
                null
            }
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
            ).toRequestBody("text/plain".toMediaTypeOrNull())
            val imuSummaryJsonBody = Gson().toJson(
                mapOf(
                    "totalSamples" to imuPoints.size,
                    "phoneSamples" to imuPoints.count { it.source == "PHONE" },
                    "cameraSamples" to imuPoints.count { it.source == "CAMERA" }
                )
            ).toRequestBody("text/plain".toMediaTypeOrNull())
            val cameraFileNameBody = recording.cameraPath
                ?.substringAfterLast('/')
                ?.toRequestBody("text/plain".toMediaTypeOrNull())
            val cameraFilePathBody = recording.cameraPath
                ?.toRequestBody("text/plain".toMediaTypeOrNull())
            val gpsLatBody = recording.latitude
                ?.toString()
                ?.toRequestBody("text/plain".toMediaTypeOrNull())
            val gpsLngBody = recording.longitude
                ?.toString()
                ?.toRequestBody("text/plain".toMediaTypeOrNull())
            kotlin.runCatching {
                NetworkModule.api.uploadRecording(
                    token = SessionManager.token().toRequestBody("text/plain".toMediaTypeOrNull()),
                    surveyorName = survey.surveyorName.toRequestBody("text/plain".toMediaTypeOrNull()),
                    areaName = survey.areaName.toRequestBody("text/plain".toMediaTypeOrNull()),
                    district = survey.district.toRequestBody("text/plain".toMediaTypeOrNull()),
                    pinCode = survey.pinCode.toRequestBody("text/plain".toMediaTypeOrNull()),
                    state = survey.state.toRequestBody("text/plain".toMediaTypeOrNull()),
                    capturedAt = capturedAt.toRequestBody("text/plain".toMediaTypeOrNull()),
                    recordingLogicalName = recording.fileName.toRequestBody("text/plain".toMediaTypeOrNull()),
                    cameraFileName = cameraFileNameBody,
                    cameraFilePath = cameraFilePathBody,
                    gpsLatitude = gpsLatBody,
                    gpsLongitude = gpsLngBody,
                    gpsTrackJson = gpsTrackJsonBody,
                    gpsTrackRawJson = gpsTrackRawJsonBody,
                    imuTrackJson = imuTrackJsonBody,
                    imuSummaryJson = imuSummaryJsonBody,
                    file = null
                )
            }.onSuccess {
                Survey360Database.get().recordingDao().update(
                    recording.copy(uploaded = true, remotePath = it.remotePath)
                )
                toast("Uploaded ${recording.fileName}")
            }.onFailure {
                val msg = NetworkModule.errorMessage(it)
                if (it is HttpException && it.code() == 401) {
                    // Token is missing/expired/invalid; force re-login.
                    SessionManager.clearSession()
                }
                toast("Upload failed: $msg")
            }
            } finally {
                uploadingRecordingIds.remove(recording.id)
                refreshRecordings()
            }
        }
    }
}
