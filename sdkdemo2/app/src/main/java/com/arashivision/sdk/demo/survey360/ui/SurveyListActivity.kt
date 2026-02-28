package com.arashivision.sdk.demo.survey360.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.arashivision.sdk.demo.base.BaseActivity
import com.arashivision.sdk.demo.base.BaseEvent
import com.arashivision.sdk.demo.databinding.ActivitySurveyListBinding
import com.arashivision.sdk.demo.ext.instaCameraManager
import com.arashivision.sdk.demo.survey360.core.CameraReconnectHelper
import com.arashivision.sdk.demo.survey360.core.GpsUtils
import com.arashivision.sdk.demo.survey360.data.Survey360Database
import com.arashivision.sdk.demo.survey360.data.SurveyEntity
import com.arashivision.sdk.demo.survey360.core.SessionManager
import com.arashivision.sdk.demo.ui.connect.ConnectViewModel
import com.arashivision.sdkcamera.camera.InstaCameraManager
import kotlinx.coroutines.launch

class SurveyListActivity : BaseActivity<ActivitySurveyListBinding, ConnectViewModel>() {
    private val adapter = SurveyAdapter(::openSurveyDashboard)
    private val createSurveyLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshSurveys()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshSurveys()
    }

    override fun initView() {
        binding.rvSurveys.layoutManager = LinearLayoutManager(this)
        binding.rvSurveys.adapter = adapter
        binding.tvSurveyor.text = "Surveyor: ${SessionManager.userName()}"
    }

    override fun initListener() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnCreateSurvey.setOnClickListener {
            createSurveyLauncher.launch(Intent(this, CreateSurveyActivity::class.java))
        }
        binding.btnReconnectCamera.setOnClickListener {
            CameraReconnectHelper.showReconnectDialog(this) { msg ->
                toast(msg)
                refreshStatus()
            }
        }
    }

    override fun onEvent(event: BaseEvent) {
        super.onEvent(event)
        refreshStatus()
    }

    private fun refreshStatus() {
        val cameraConnected = instaCameraManager.cameraConnectedType in arrayOf(
            InstaCameraManager.CONNECT_TYPE_WIFI,
            InstaCameraManager.CONNECT_TYPE_USB
        )
        binding.tvCameraStatus.text = if (cameraConnected) "Camera: Connected" else "Camera: Disconnected"
        binding.tvGpsStatus.text = if (GpsUtils.isGpsEnabled()) "GPS: ON" else "GPS: OFF"
    }

    private fun refreshSurveys() {
        lifecycleScope.launch {
            val surveys = Survey360Database.get().surveyDao().getAll()
            adapter.submit(surveys)
            binding.tvEmpty.visibility =
                if (surveys.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        }
    }

    private fun openSurveyDashboard(survey: SurveyEntity) {
        startActivity(
            Intent(this, SurveyDashboardActivity::class.java)
                .putExtra(EXTRA_SURVEY_ID, survey.id)
        )
    }

    companion object {
        const val EXTRA_SURVEY_ID = "extra_survey_id"
    }
}
