package com.arashivision.sdk.demo.survey360.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.arashivision.sdk.demo.R
import com.arashivision.sdk.demo.base.BaseActivity
import com.arashivision.sdk.demo.base.BaseEvent
import com.arashivision.sdk.demo.base.EventStatus
import com.arashivision.sdk.demo.databinding.ActivityWelcomeConnectBinding
import com.arashivision.sdk.demo.survey360.core.ConnectivityUtils
import com.arashivision.sdk.demo.survey360.core.SessionManager
import com.arashivision.sdk.demo.ui.connect.ConnectEvent
import com.arashivision.sdk.demo.ui.connect.ConnectViewModel
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions

class WelcomeConnectActivity : BaseActivity<ActivityWelcomeConnectBinding, ConnectViewModel>() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { checkPermissions() }
            .onFailure {
                binding.tvStatus.text = "Permission setup failed: ${it.message ?: "unknown error"}"
            }
    }

    override fun initView() {
        binding.tvGreeting.text = getString(R.string.survey360_greeting, SessionManager.userName())
    }

    override fun initListener() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnConnectWifi.setOnClickListener { viewModel.connectDeviceByWiFi() }
        binding.btnConnectUsb.setOnClickListener { viewModel.connectDeviceByUsb() }
        binding.btnDisconnectCamera.setOnClickListener {
            viewModel.disconnectCamera()
            binding.tvStatus.text = "Disconnecting camera..."
        }
        binding.btnContinueSurveys.setOnClickListener {
            startActivity(Intent(this, SurveyListActivity::class.java))
        }
        binding.btnLogout.setOnClickListener {
            viewModel.disconnectCamera()
            SessionManager.clearSession()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    override fun onEvent(event: BaseEvent) {
        super.onEvent(event)
        when (event) {
            is ConnectEvent.ConnectDeviceEvent -> {
                when (event.status) {
                    EventStatus.START -> binding.tvStatus.text = "Connecting to camera..."
                    EventStatus.SUCCESS -> {
                        val mode = when (event.connectType) {
                            InstaCameraManager.CONNECT_TYPE_WIFI -> "WiFi"
                            InstaCameraManager.CONNECT_TYPE_USB -> "USB"
                            else -> "Unknown"
                        }
                        val hasInternet = ConnectivityUtils.isInternetAvailable()
                        val hint = if (!hasInternet) {
                            "\nNo internet detected. Use mobile data or switch network before upload."
                        } else {
                            ""
                        }
                        binding.tvStatus.text = "Camera connected via $mode$hint"
                        startActivity(Intent(this, SurveyListActivity::class.java))
                    }
                    EventStatus.FAILED -> {
                        binding.tvStatus.text = "Camera connection failed (${event.errorCode ?: -1})"
                    }
                    else -> Unit
                }
            }
            ConnectEvent.CameraDisconnectedEvent -> binding.tvStatus.text = "Camera disconnected"
        }
    }

    private fun checkPermissions() {
        val req = XXPermissions.with(this)
            .permission(Permission.ACCESS_FINE_LOCATION, Permission.ACCESS_COARSE_LOCATION)
        // On Android 13+, request media read permissions only.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            req.permission(Permission.READ_MEDIA_IMAGES, Permission.READ_MEDIA_VIDEO, Permission.READ_MEDIA_AUDIO)
        }
        req.request { _, allGranted ->
            if (!allGranted) {
                binding.tvStatus.text = "Required permissions denied. Grant permissions and try again."
            }
        }
    }
}
