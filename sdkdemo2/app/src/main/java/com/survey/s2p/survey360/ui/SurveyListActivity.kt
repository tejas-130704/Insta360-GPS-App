package com.survey.s2p.survey360.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.survey.s2p.base.BaseActivity
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.databinding.ActivitySurveyListBinding
import com.survey.s2p.survey360.core.ConnectivityUtils
import com.survey.s2p.survey360.data.Survey360Database
import com.survey.s2p.survey360.data.SurveyEntity
import com.survey.s2p.survey360.core.SessionManager
import com.survey.s2p.ui.connect.ConnectViewModel
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch

class SurveyListActivity : BaseActivity<ActivitySurveyListBinding, ConnectViewModel>() {
    override fun createViewBinding(): ActivitySurveyListBinding =
        ActivitySurveyListBinding.inflate(layoutInflater)

    override fun createActivityViewModel(): ConnectViewModel =
        ViewModelProvider(this)[ConnectViewModel::class.java]

    private val adapter = SurveyAdapter(::openSurveyDashboard)
    private val createSurveyLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshSurveys()
    }

    override fun onResume() {
        super.onResume()
        if (ConnectivityUtils.isInternetAvailable()) {
            SessionManager.markOnlineNow()
        } else if (SessionManager.shouldAutoLogoutDueToOffline(offlineHours = 48)) {
            SessionManager.clearSession()
            startActivity(
                Intent(this, LoginActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
            finish()
            return
        }
        checkPermissions()
        refreshSurveys()
    }

    override fun initView() {
        binding.rvSurveys.layoutManager = LinearLayoutManager(this)
        binding.rvSurveys.adapter = adapter
        binding.tvSurveyor.text = getString(com.survey.s2p.R.string.survey360_greeting, SessionManager.userName())
        // Camera reconnect is now handled from the preview page; hide the old button here.
        binding.btnReconnectCamera.visibility = View.GONE
    }

    override fun initListener() {
        binding.btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Logout")
                .setMessage("Are you sure you want to log out?")
                .setPositiveButton("Logout") { _, _ ->
                    viewModel.disconnectCamera()
                    SessionManager.clearSession()
                    startActivity(
                        Intent(this, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                    finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        binding.btnCreateSurvey.setOnClickListener {
            createSurveyLauncher.launch(Intent(this, CreateSurveyActivity::class.java))
        }
    }

    override fun onEvent(event: BaseEvent) {
        super.onEvent(event)
    }

    private fun checkPermissions() {
        val req = XXPermissions.with(this)
            .permission(Permission.ACCESS_FINE_LOCATION, Permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            req.permission(
                Permission.READ_MEDIA_IMAGES,
                Permission.READ_MEDIA_VIDEO,
                Permission.READ_MEDIA_AUDIO
            )
        }
        req.request { _, allGranted ->
            if (!allGranted) {
                toast("Required permissions denied. Grant permissions and try again.")
            }
        }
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
                .putExtra(EXTRA_SURVEY_AREA_NAME, survey.areaName)
        )
    }

    companion object {
        const val EXTRA_SURVEY_ID = "extra_survey_id"
        const val EXTRA_SURVEY_AREA_NAME = "extra_survey_area_name"
    }
}
