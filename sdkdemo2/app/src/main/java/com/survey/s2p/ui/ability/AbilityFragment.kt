package com.survey.s2p.ui.ability

import android.content.Intent
import com.survey.s2p.R
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.BaseFragment
import com.survey.s2p.base.EventStatus.FAILED
import com.survey.s2p.base.EventStatus.START
import com.survey.s2p.base.EventStatus.SUCCESS
import com.survey.s2p.databinding.FragmentAbilityBinding
import com.survey.s2p.ext.instaCameraManager
import com.survey.s2p.ext.isPrimaryConnect
import com.survey.s2p.ui.shot.ShotActivity
import com.survey.s2p.ui.upgrade.FwUpgradeActivity
import com.survey.s2p.ui.wifi.WiFiSettingActivity
import com.arashivision.sdkcamera.camera.InstaCameraManager

class AbilityFragment : BaseFragment<FragmentAbilityBinding, AbilityViewModel>() {

    override fun initView() {
        super.initView()
        binding.tvCameraBeep.text = getString(R.string.ability_camera_beep, getString(R.string.off))
        updateUi(
            instaCameraManager.cameraConnectedType != InstaCameraManager.CONNECT_TYPE_NONE,
            instaCameraManager.cameraConnectedType
        )
    }

    override fun initListener() {
        super.initListener()

        binding.tvCameraBeep.setOnClickListener {
            instaCameraManager.setCameraBeepSwitch(!instaCameraManager.isCameraBeep)
            val beep = getString(if (instaCameraManager.isCameraBeep) R.string.on else R.string.off)
            binding.tvCameraBeep.text = getString(R.string.ability_camera_beep, beep)
        }

        binding.tvFormatSd.setOnClickListener {
            viewModel.formatSdCard()
        }

        binding.tvShutdown.setOnClickListener {
            viewModel.shutdownCamera()
        }

        binding.tvFirmwareUpgrade.setOnClickListener {
            activity?.let { startActivity(Intent(it, FwUpgradeActivity::class.java)) }
        }

        binding.tvCapture.setOnClickListener {
            activity?.let { startActivity(Intent(it, ShotActivity::class.java)) }
        }

        binding.tvActiveCamera.setOnClickListener {
            viewModel.activeCamera()
        }

        binding.tvWifiSetting.setOnClickListener {
            activity?.let { startActivity(Intent(it, WiFiSettingActivity::class.java)) }
        }
    }

    override fun onEvent(event: BaseEvent?) {
        super.onEvent(event)
        when (event) {
            is BaseEvent.CameraStatusChangedEvent -> updateUi(event.enable, event.connectType)
            is AbilityEvent.FormatSdCardEvent -> {
                when (event.status) {
                    START -> showLoading(R.string.ability_formatting_sd_card)
                    SUCCESS -> {
                        hideLoading()
                        toast(R.string.ability_format_sd_card_success)
                    }

                    FAILED -> {
                        hideLoading()
                        toast(R.string.ability_format_sd_card_failed)
                    }

                    else -> {}
                }
            }

            is AbilityEvent.ActiveCameraEvent -> {
                when (event.status) {
                    START -> showLoading(R.string.ability_activating_camera)
                    SUCCESS -> {
                        hideLoading()
                        toast(R.string.ability_active_camera_success)
                    }

                    FAILED -> {
                        hideLoading()
                        toast(getString(R.string.ability_active_camera_failed, event.error))
                    }

                    else -> {}
                }
            }
        }
    }

    private fun updateUi(enable: Boolean, connectType: Int) {
        binding.tvCapture.isEnabled = enable
        binding.tvShutdown.isEnabled = enable
        binding.tvFirmwareUpgrade.isEnabled = enable && isPrimaryConnect(connectType)
        binding.tvCameraBeep.isEnabled = enable
        binding.tvFormatSd.isEnabled = enable
        binding.tvActiveCamera.isEnabled = enable
        binding.tvWifiSetting.isEnabled = enable

        if (enable) {
            val beep = getString(if (instaCameraManager.isCameraBeep) R.string.on else R.string.off)
            binding.tvCameraBeep.text = getString(R.string.ability_camera_beep, beep)
        }
    }

}
