package com.survey.s2p.survey360.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import com.survey.s2p.R
import com.survey.s2p.base.BaseActivity
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus
import com.survey.s2p.databinding.ActivityWelcomeConnectBinding
import com.survey.s2p.ext.instaCameraManager
import com.survey.s2p.survey360.core.ConnectivityUtils
import com.survey.s2p.survey360.core.SessionManager
import com.survey.s2p.ui.connect.ConnectEvent
import com.survey.s2p.ui.connect.ConnectViewModel
import androidx.lifecycle.Lifecycle
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions

import androidx.lifecycle.ViewModelProvider

class WelcomeConnectActivity : BaseActivity<ActivityWelcomeConnectBinding, ConnectViewModel>() {
    override fun createViewBinding(): ActivityWelcomeConnectBinding =
        ActivityWelcomeConnectBinding.inflate(layoutInflater)

    override fun createActivityViewModel(): ConnectViewModel =
        ViewModelProvider(this)[ConnectViewModel::class.java]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { checkPermissions() }
            .onFailure {
                binding.tvStatus.text = "Permission setup failed: ${it.message ?: "unknown error"}"
            }
    }

    override fun initView() {
        binding.tvGreeting.text = getString(R.string.survey360_greeting, SessionManager.userName())
        // Keep this screen as a simple greeting/permissions screen; camera connect
        // controls are now handled from the preview page instead.
        binding.btnConnectWifi.visibility = View.GONE
        binding.btnConnectUsb.visibility = View.GONE
        binding.btnDisconnectCamera.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        refreshCameraStatus()
    }

    private fun refreshCameraStatus() {
        val t = instaCameraManager.cameraConnectedType
        if (t == InstaCameraManager.CONNECT_TYPE_WIFI || t == InstaCameraManager.CONNECT_TYPE_USB) {
            val mode = if (t == InstaCameraManager.CONNECT_TYPE_WIFI) "WiFi" else "USB"
            binding.tvStatus.text = "Camera connected via $mode"
        } else if (t != InstaCameraManager.CONNECT_TYPE_BLE) {
            binding.tvStatus.text = "Waiting for camera connection..."
        }
    }

    override fun initListener() {
        binding.btnContinueSurveys.setOnClickListener {
            startActivity(Intent(this, SurveyListActivity::class.java))
        }
        binding.btnLogout.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Logout")
                .setMessage("Are you sure you want to log out?")
                .setPositiveButton("Logout") { _, _ ->
                    viewModel.disconnectCamera()
                    SessionManager.clearSession()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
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
                        // Only auto-navigate when user connected from this screen (we're in foreground).
                        // Reconnect from Survey/Preview must not open a new Survey screen.
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            startActivity(Intent(this, SurveyListActivity::class.java))
                        }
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
