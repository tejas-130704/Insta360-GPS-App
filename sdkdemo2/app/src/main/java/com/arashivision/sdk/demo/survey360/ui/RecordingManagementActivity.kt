package com.arashivision.sdk.demo.survey360.ui

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.arashivision.sdk.demo.base.BaseActivity
import com.arashivision.sdk.demo.base.BaseEvent
import com.arashivision.sdk.demo.databinding.ActivityRecordingManagementBinding
import com.arashivision.sdk.demo.survey360.core.ConnectivityUtils
import com.arashivision.sdk.demo.survey360.core.SessionManager
import com.arashivision.sdk.demo.survey360.data.RecordingEntity
import com.arashivision.sdk.demo.survey360.data.Survey360Database
import com.arashivision.sdk.demo.survey360.network.NetworkModule
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingManagementActivity : BaseActivity<ActivityRecordingManagementBinding, com.arashivision.sdk.demo.base.BaseViewModel>() {
    private var surveyId: Long = -1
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
        binding.tvNetworkHint.text = if (ConnectivityUtils.isInternetAvailable()) {
            "Internet available"
        } else {
            "No internet. Connect via mobile data or switch network before upload."
        }
        refreshRecordings()
    }

    override fun onEvent(event: BaseEvent) = Unit

    private fun refreshRecordings() {
        lifecycleScope.launch {
            val list = Survey360Database.get().recordingDao().getBySurvey(surveyId)
            adapter.submit(list)
            binding.tvEmpty.visibility = if (list.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        }
    }

    private fun deleteRecording(recording: RecordingEntity) {
        lifecycleScope.launch {
            Survey360Database.get().recordingDao().deleteById(recording.id)
            if (!recording.localPath.isNullOrBlank()) {
                File(recording.localPath).delete()
            }
            refreshRecordings()
        }
    }

    private fun uploadRecording(recording: RecordingEntity) {
        lifecycleScope.launch {
            if (!ConnectivityUtils.isInternetAvailable()) {
                toast("No internet available for upload")
                return@launch
            }
            val survey = Survey360Database.get().surveyDao().getById(surveyId) ?: run {
                toast("Survey not found")
                return@launch
            }
            val filePart = recording.localPath?.let { path ->
                val file = File(path)
                if (file.exists()) {
                    MultipartBody.Part.createFormData(
                        "file",
                        file.name,
                        file.asRequestBody("video/*".toMediaTypeOrNull())
                    )
                } else null
            }
            val capturedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(Date(recording.capturedAtEpochMs))
            kotlin.runCatching {
                NetworkModule.api.uploadRecording(
                    token = SessionManager.token().toRequestBody("text/plain".toMediaTypeOrNull()),
                    surveyorName = survey.surveyorName.toRequestBody("text/plain".toMediaTypeOrNull()),
                    areaName = survey.areaName.toRequestBody("text/plain".toMediaTypeOrNull()),
                    district = survey.district.toRequestBody("text/plain".toMediaTypeOrNull()),
                    pinCode = survey.pinCode.toRequestBody("text/plain".toMediaTypeOrNull()),
                    state = survey.state.toRequestBody("text/plain".toMediaTypeOrNull()),
                    capturedAt = capturedAt.toRequestBody("text/plain".toMediaTypeOrNull()),
                    file = filePart
                )
            }.onSuccess {
                Survey360Database.get().recordingDao().update(
                    recording.copy(uploaded = true, remotePath = it.remotePath)
                )
                toast("Uploaded ${recording.fileName}")
                refreshRecordings()
            }.onFailure {
                toast("Upload failed: ${it.message}")
            }
        }
    }
}
