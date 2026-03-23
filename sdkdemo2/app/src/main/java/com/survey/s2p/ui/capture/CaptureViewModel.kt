package com.survey.s2p.ui.capture

import androidx.lifecycle.viewModelScope
import com.arashivision.graphicpath.render.source.AssetInfo
import com.arashivision.insta360.basemedia.asset.WindowCropInfo
import com.survey.s2p.base.BaseViewModel
import com.survey.s2p.base.EventStatus
import com.survey.s2p.capture.CameraOfflineData
import com.survey.s2p.ext.connectivityManager
import com.survey.s2p.ext.instaCameraManager
import com.survey.s2p.ext.setCaptureSettingValue
import com.survey.s2p.pref.Pref
import com.survey.s2p.ui.capture.CaptureEvent.CameraWiFiDisconnectEvent
import com.survey.s2p.util.NetworkManager
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.arashivision.sdkcamera.camera.callback.ICameraOperateCallback
import com.arashivision.sdkcamera.camera.callback.ICaptureStatusListener
import com.arashivision.sdkcamera.camera.callback.ICaptureSupportConfigCallback
import com.arashivision.sdkcamera.camera.callback.ILiveStatusListener
import com.arashivision.sdkcamera.camera.callback.IPreviewStatusListener
import com.arashivision.sdkcamera.camera.model.CaptureMode
import com.arashivision.sdkcamera.camera.model.CaptureSetting
import com.arashivision.sdkcamera.camera.preview.GyroData
import com.arashivision.sdkmedia.params.RenderModel
import com.arashivision.sdkmedia.player.capture.CaptureParamsBuilderV2
import com.arashivision.sdkmedia.player.capture.InstaCapturePlayerView
import com.elvishew.xlog.Logger
import com.elvishew.xlog.XLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Objects
import kotlin.coroutines.resume

class CaptureViewModel : BaseViewModel(), IPreviewStatusListener, ICaptureStatusListener {

    private val logger: Logger = XLog.tag(CaptureViewModel::class.java.simpleName).build()

    private var openPreviewStreamListener: ((Boolean) -> Unit)? = null
    private var isFetchingOptions: Boolean = false
    private var isStreamOpened: Boolean = false
    private var isRecoveringPreview: Boolean = false
    private var appRecordingActive: Boolean = false
    private var pendingStopSyncAfterReconnect: Boolean = false
    private var lastRestartEmitAtMs: Long = 0L
    private var watchdogStarted: Boolean = false
    private var lastAutoRecoverAtMs: Long = 0L
    private val previewOpenTimeoutMs = 6000L
    private var lastPreviewParamsEventAtMs: Long = 0L
    private var isOpeningPreviewStream: Boolean = false
    private var initCaptureInProgress: Boolean = false
    private var needsReinitAfterDisconnect: Boolean = false
    private var onCameraGyroDataListener: ((List<GyroData>) -> Unit)? = null

    lateinit var cameraOfflineData: CameraOfflineData
        private set


    private var isLiving = false

    init {
        // 进入拍摄页锁屏，防止用户操作相机，引起参数不同步的问题
        instaCameraManager.setCameraLockScreen(true)
    }

    fun getCaptureSettingSupportValueList(captureSetting: CaptureSetting): List<Any> {
        val captureMode = cameraOfflineData.currentCaptureMode
        return when (captureSetting) {
            CaptureSetting.EXPOSURE -> instaCameraManager.getSupportExposureList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.EV -> instaCameraManager.getSupportEVList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.EV_INTERVAL -> instaCameraManager.getSupportEVIntervalList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.SHUTTER -> instaCameraManager.getSupportShutterList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.SHUTTER_MODE -> instaCameraManager.getSupportShutterModeList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.ISO -> instaCameraManager.getSupportISOList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.ISO_TOP_LIMIT -> instaCameraManager.getSupportISOTopLimitList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.RECORD_RESOLUTION -> instaCameraManager.getSupportRecordResolutionList(
                captureMode
            ).sortedBy { it.nativeValue }

            CaptureSetting.PHOTO_RESOLUTION -> instaCameraManager.getSupportPhotoResolutionList(
                captureMode
            ).sortedBy { it.nativeValue }

            CaptureSetting.WB -> instaCameraManager.getSupportWBList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.AEB -> instaCameraManager.getSupportAEBList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.INTERVAL -> instaCameraManager.getSupportIntervalList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.GAMMA_MODE -> instaCameraManager.getSupportGammaModeList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.RAW_TYPE -> instaCameraManager.getSupportRawTypeList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.RECORD_DURATION -> instaCameraManager.getSupportRecordDurationList(
                captureMode
            ).sortedBy { it.nativeValue }

            CaptureSetting.DARK_EIS_ENABLE -> instaCameraManager.getSupportDarkEisList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.PANO_EXPOSURE_MODE -> instaCameraManager.getSupportPanoExposureList(
                captureMode
            ).sortedBy { it.nativeValue }

            CaptureSetting.BURST_CAPTURE -> instaCameraManager.getSupportBurstCaptureList(
                captureMode
            ).sortedBy { it.time }

            CaptureSetting.INTERNAL_SPLICING -> instaCameraManager.getSupportInternalSplicingList(
                captureMode
            ).sortedBy { it.nativeValue }

            CaptureSetting.HDR_STATUS -> instaCameraManager.getSupportHdrStatusList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.PHOTO_HDR_TYPE -> instaCameraManager.getSupportPhotoHdrTypeList(
                captureMode
            ).sortedBy { it.nativeValue }

            CaptureSetting.LIVE_BITRATE -> instaCameraManager.getSupportLiveBitrateList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.I_LOG -> instaCameraManager.getSupportILogStatusList(captureMode)
                .sortedBy { it.nativeValue }

            CaptureSetting.LATENCY -> {
                val sortedBy = instaCameraManager.getSupportLatencyList(captureMode).sortedBy { it.nativeValue }
                sortedBy
            }

            CaptureSetting.ACCELERATE_FREQUENCY -> {
                val sortedBy = instaCameraManager.getSupportAccelerateFrequencyList(captureMode).sortedBy { it.nativeValue }
                sortedBy
            }
        }
    }

    fun getCaptureParams(): CaptureParamsBuilderV2 {
        return CaptureParamsBuilderV2().apply {
            if (Pref.getCaptureActivityPlaneStitch()) {
                this.renderModel = RenderModel.PLANE_STITCH
                this.setScreenRatio(2, 1)
            }
            this.stabCacheFrameNum = Pref.getStabCacheFrameNum()
        }
    }

    /**
     * Apply a low-latency preview profile for the current capture mode (used by Survey dashboard).
     * Uses the smallest latency value supported for the current mode. Does not change recording
     * resolution or quality; only impacts how the preview stream is delivered.
     */
    fun applyLowLatencyPreviewProfile() {
        if (!::cameraOfflineData.isInitialized) return
        val mode = cameraOfflineData.currentCaptureMode
        if (!mode.isVideoMode) return
        kotlin.runCatching {
            val support = getCaptureSettingSupportValueList(CaptureSetting.LATENCY)
            val best = support.firstOrNull() ?: return
            setCaptureSettingValue(mode, CaptureSetting.LATENCY, best)
        }
    }

    fun initCapture() {
        if (initCaptureInProgress) return
        logger.d("initCapture function invoke")
        viewModelScope.launch {
            initCaptureInProgress = true
            try {
                emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.START))
                // 获取相机参数
                emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.PROGRESS, CaptureEvent.InitStep.FETCH_CAMERA_OPTIONS))
                val fetchCameraOptionsResult = fetchCameraOptions()
                if (!fetchCameraOptionsResult) {
                    emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.FAILED, CaptureEvent.InitStep.FETCH_CAMERA_OPTIONS))
                    return@launch
                }

            // 放在获取相机参数之后
            // 检查镜头是否为全景，如果不是则切换至全景
            emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.PROGRESS, CaptureEvent.InitStep.CHECK_SENSOR))
                val checkCameraSensorResult = checkCameraSensorMode()
                if (!checkCameraSensorResult) {
                    emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.FAILED, CaptureEvent.InitStep.CHECK_SENSOR))
                    return@launch
                }

            // http通信需先绑定相机网络
                NetworkManager.cameraNet?.let {
                    connectivityManager.bindProcessToNetwork(it)
                } ?: run {
                    emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.FAILED, CaptureEvent.InitStep.INIT_SUPPORT_CONFIG))
                    return@launch
                }

            // 初始化json配置
            emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.PROGRESS, CaptureEvent.InitStep.INIT_SUPPORT_CONFIG))
                val initCameraSupportConfigResult = initCameraSupportConfig()
                // http通信需先绑定相机网络
                connectivityManager.bindProcessToNetwork(null)
                if (!initCameraSupportConfigResult) {
                    emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.FAILED, CaptureEvent.InitStep.INIT_SUPPORT_CONFIG))
                    return@launch
                }

                logger.d("initCapture create CameraOfflineData object")
                cameraOfflineData = CameraOfflineData()

                instaCameraManager.setPreviewStatusChangedListener(this@CaptureViewModel)
                instaCameraManager.setCaptureStatusListener(this@CaptureViewModel)
                startConnectionWatchdog()

            // 开启预览流
                emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.PROGRESS, CaptureEvent.InitStep.OPEN_PREVIEW_STREAM))
                val openPreviewStreamResult = openPreviewStream()
                if (!openPreviewStreamResult) {
                    emitEvent(CaptureEvent.InitCaptureEvent(EventStatus.FAILED, CaptureEvent.InitStep.OPEN_PREVIEW_STREAM))
                    return@launch
                }

            // 旧拍摄流程需要在预览流开启之后，将app校验合法性之后的Offline拍摄参数设置给相机
                if (instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == false) {
                    logger.d("[Old Capture Control Flow] set offline capture setting value to camera")
                    setOfflineCaptureSettingValueToCamera()
                }

            // 开启预览流之后可能导致某些参数发生变化，需要重新获取相机参数
                fetchCameraOptions()

                updateSDRemaining()

                emitEvent(
                    CaptureEvent.InitCaptureEvent(
                        EventStatus.SUCCESS,
                        captureModeList = instaCameraManager.supportCaptureMode,
                        currentCaptureMode = cameraOfflineData.currentCaptureMode,
                        isSingleClickAction = isSingleClickAction()
                    )
                )
                needsReinitAfterDisconnect = false
            } finally {
                initCaptureInProgress = false
            }
        }
    }

    fun updateSDRemaining(fetchOptions: Boolean = false) {
        viewModelScope.launch {
            if (fetchOptions) {
                // 延迟一秒,等待生效
                delay(2000)
                instaCameraManager.fetchCameraOptions(object : ICameraOperateCallback {
                    override fun onSuccessful() {
                        val remaining = instaCameraManager.getRemaining(cameraOfflineData.currentCaptureMode)
                        emitEvent(CaptureEvent.UpdateRemainingEvent(cameraOfflineData.currentCaptureMode, remaining, instaCameraManager.cameraStorageFreeSpace))
                    }

                    override fun onFailed() {}
                    override fun onCameraConnectError() {}
                })
            } else {
                val remaining = instaCameraManager.getRemaining(cameraOfflineData.currentCaptureMode)
                emitEvent(CaptureEvent.UpdateRemainingEvent(cameraOfflineData.currentCaptureMode, remaining, instaCameraManager.cameraStorageFreeSpace))
            }
        }
    }

    fun switchCaptureMode(position: Int) {
        emitEvent(CaptureEvent.SwitchCaptureModeEvent(EventStatus.START))
        viewModelScope.launch {
            if (position > instaCameraManager.supportCaptureMode.size - 1) {
                emitEvent(CaptureEvent.SwitchCaptureModeEvent(EventStatus.FAILED))
                return@launch
            }
            val captureMode = instaCameraManager.supportCaptureMode[position]
            // 下发切换拍摄模式命令
            val result = cameraOfflineData.setCaptureMode(captureMode)
            if (!result) {
                emitEvent(CaptureEvent.SwitchCaptureModeEvent(EventStatus.FAILED, captureMode, isSingleClickAction(captureMode)))
                return@launch
            }
            // 将新的拍摄模式的offline参数设置给相机
            if (instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == false) {
                setOfflineCaptureSettingValueToCamera()
            }
            //直播时需要把预览流的类型设置为直播类型，需要重启预览流
            if (captureMode.isLiveMode && instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == false) {
                openPreviewStream(isReopen = true, isLive = false)
            }
            updateSDRemaining()
            emitEvent(CaptureEvent.SwitchCaptureModeEvent(EventStatus.SUCCESS, captureMode, isSingleClickAction(captureMode)))
        }
    }

    private fun startLive() {
        val currentCaptureMode = cameraOfflineData.currentCaptureMode
        if (!currentCaptureMode.isLiveMode) {
            return
        }
        val liveRtmp = Pref.getLiveRtmp()
        if (liveRtmp.isEmpty()) {
            emitEvent(CaptureEvent.CameraLiveEvent(CaptureEvent.LiveStatus.RTMP_EMPTY))
            return
        }
        emitEvent(CaptureEvent.CameraLiveEvent(CaptureEvent.LiveStatus.START_LIVE))

        instaCameraManager.startLive(
            liveRtmp,
            NetworkManager.mobileNet?.networkHandle ?: -1,
            object : ILiveStatusListener {
                override fun onLivePushStarted() {
                    logger.d("onLivePushStarted")
                    isLiving = true
                    emitEvent(CaptureEvent.CameraLiveEvent(CaptureEvent.LiveStatus.PUSH_STARTED))
                }

                override fun onLivePushFinished() {
                    logger.d("onLivePushFinished")
                    isLiving = false
                    emitEvent(CaptureEvent.CameraLiveEvent(CaptureEvent.LiveStatus.PUSH_FINISHED))
                }

                override fun onLivePushError(error: Int, desc: String?) {
                    logger.d("onLivePushError  error=$error   desc=$desc")
                    isLiving = false
                    emitEvent(CaptureEvent.CameraLiveEvent(CaptureEvent.LiveStatus.PUSH_ERROR))
                }

                override fun onLiveFpsUpdate(fps: Int) {
                    logger.d("onLiveFpsUpdate")
                }
            }
        )
    }

    private fun stopLive() {
        emitEvent(CaptureEvent.CameraLiveEvent(CaptureEvent.LiveStatus.STOP_LIVE))
        instaCameraManager.stopLive()
    }

    fun isSingleClickAction(captureMode: CaptureMode = cameraOfflineData.currentCaptureMode): Boolean {
        return captureMode.isPhotoMode && captureMode !in listOf(
            CaptureMode.INTERVAL_SHOOTING,
            CaptureMode.STARLAPSE_SHOOTING
        )
    }

    fun startCapture() {
        val currentCaptureMode = cameraOfflineData.currentCaptureMode

        suspend fun reopen(isLive: Boolean, isRecord: Boolean) {
            if (instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == false) {
                openPreviewStream(true, isLive, isRecord)
            }
        }
        viewModelScope.launch {
            // 处理单点击拍照逻辑
            if (isSingleClickAction()) {
                reopen(isLive = false, isRecord = false)
                takePhotos(currentCaptureMode)
            } else {
                // 处理录制/直播逻辑
                when {
                    currentCaptureMode.isLiveMode && !isLiving -> {
                        reopen(isLive = true, isRecord = false)
                        startLive()
                    }

                    currentCaptureMode.isLiveMode && isLiving -> stopLive()
                    !currentCaptureMode.isLiveMode && !instaCameraManager.isCameraWorking -> {
                        reopen(isLive = false, isRecord = true)
                        startRecord(currentCaptureMode)
                    }

                    !currentCaptureMode.isLiveMode && instaCameraManager.isCameraWorking -> stopRecord(currentCaptureMode)

                    else -> {}
                }
            }

        }
    }

    fun hasPendingStopSync(): Boolean = pendingStopSyncAfterReconnect

    fun queueStopOnReconnect() {
        pendingStopSyncAfterReconnect = true
    }

    fun forceStopCurrentRecordingFromUi() {
        pendingStopSyncAfterReconnect = true
        viewModelScope.launch {
            stopCurrentCaptureBestEffort()
        }
    }

    private fun startRecord(captureMode: CaptureMode) {
        if (isSingleClickAction()) return
        if (!InstaCameraManager.getInstance().isSdCardEnabled) {
            emitEvent(CaptureEvent.CameraCaptureEvent(captureMode = captureMode, isSingleClickAction = isSingleClickAction(), CaptureEvent.CaptureStatus.SD_DISABLE))
            return
        }
        when (captureMode) {
            CaptureMode.RECORD_NORMAL -> instaCameraManager.startNormalRecord()
            CaptureMode.BULLETTIME -> instaCameraManager.startBulletTime()
            CaptureMode.TIMELAPSE -> instaCameraManager.startTimeLapse()
            CaptureMode.HDR_RECORD -> instaCameraManager.startHDRRecord()
            CaptureMode.TIME_SHIFT -> instaCameraManager.startTimeShift()
            CaptureMode.LOOPER_RECORDING -> instaCameraManager.startLooperRecord()
            CaptureMode.SUPER_RECORD -> instaCameraManager.startSuperRecord()
            CaptureMode.SLOW_MOTION -> instaCameraManager.startSlowMotionRecord()
            CaptureMode.SELFIE_RECORD -> instaCameraManager.startSelfieRecord()
            CaptureMode.PURE_RECORD -> instaCameraManager.startPureRecord()
            CaptureMode.INTERVAL_SHOOTING -> instaCameraManager.startIntervalShooting()
            CaptureMode.STARLAPSE_SHOOTING -> instaCameraManager.startStarLapseShooting()
            else -> {}
        }
    }

    private fun takePhotos(captureMode: CaptureMode) {
        if (!isSingleClickAction()) return
        when (captureMode) {
            CaptureMode.CAPTURE_NORMAL -> instaCameraManager.startNormalCapture()
            CaptureMode.HDR_CAPTURE -> instaCameraManager.startHDRCapture()
            CaptureMode.NIGHT_SCENE -> instaCameraManager.startNightScene()
            CaptureMode.BURST -> instaCameraManager.startBurstCapture()
            else -> {}
        }
    }

    private fun stopRecord(captureMode: CaptureMode) {
        if (isSingleClickAction()) return
        when (captureMode) {
            CaptureMode.RECORD_NORMAL -> instaCameraManager.stopNormalRecord()
            CaptureMode.BULLETTIME -> instaCameraManager.stopBulletTime()
            CaptureMode.TIMELAPSE -> instaCameraManager.stopTimeLapse()
            CaptureMode.HDR_RECORD -> instaCameraManager.stopHDRRecord()
            CaptureMode.TIME_SHIFT -> instaCameraManager.stopTimeShift()
            CaptureMode.LOOPER_RECORDING -> instaCameraManager.stopLooperRecord()
            CaptureMode.SUPER_RECORD -> instaCameraManager.stopSuperRecord()
            CaptureMode.SLOW_MOTION -> instaCameraManager.stopSlowMotionRecord()
            CaptureMode.SELFIE_RECORD -> instaCameraManager.stopSelfieRecord()
            CaptureMode.PURE_RECORD -> instaCameraManager.stopPureRecord()
            CaptureMode.INTERVAL_SHOOTING -> instaCameraManager.stopIntervalShooting()
            CaptureMode.STARLAPSE_SHOOTING -> instaCameraManager.stopStarLapseShooting()
            else -> {}
        }
    }


    private suspend fun setOfflineCaptureSettingValueToCamera(): Boolean {
        logger.d("setOfflineCaptureSettingValueToCamera function invoke")
        return suspendCancellableCoroutine {
            logger.d("setOfflineCaptureSettingValueToCamera current capture mode is ${cameraOfflineData.currentCaptureMode}")
            with(instaCameraManager) {
                // 批量设置
                beginSettingOptions()
                getSupportCaptureSettingList(cameraOfflineData.currentCaptureMode).forEach { setting ->
                    val value = cameraOfflineData.getCaptureSetting(
                        cameraOfflineData.currentCaptureMode,
                        setting
                    )
                    logger.d("$setting = $value")
                    setCaptureSettingValue(cameraOfflineData.currentCaptureMode, setting, value)
                }
                if (instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == true) {
                    commitSettingOptions { code -> it.resume(code == 0) }
                } else {
                    commitSettingOptions(null)
                    it.resume(true)
                }
            }
        }
    }


    private suspend fun openPreviewStream(isReopen: Boolean = false, isLive: Boolean = false, isRecord: Boolean = false): Boolean {
        if (isOpeningPreviewStream) {
            return instaCameraManager.previewStatus == InstaCameraManager.PREVIEW_STATUS_OPENED
        }
        isOpeningPreviewStream = true
        try {
            val result = withTimeoutOrNull(previewOpenTimeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    logger.d("openPreviewStream function invoke")
                    var completed = false
                    openPreviewStreamListener = listener@{ success ->
                        if (completed) return@listener
                        completed = true
                        logger.d("openPreviewStream result : $success")
                        instaCameraManager.setStreamEncode()
                        if (success && isReopen) emitRestartPlayerEvent()
                        if (continuation.isActive) {
                            continuation.resume(success)
                        }
                        openPreviewStreamListener = null
                    }
                    val previewStreamType =
                        if (isLive) InstaCameraManager.PREVIEW_TYPE_LIVE else if (isRecord) InstaCameraManager.PREVIEW_TYPE_RECORD else InstaCameraManager.PREVIEW_TYPE_NORMAL
                    if (isReopen) {
                        emitEvent(CaptureEvent.ReopenPreviewStreamEvent)
                        instaCameraManager.restartPreviewStream(previewStreamType)
                    } else {
                        instaCameraManager.startPreviewStream(previewStreamType)
                    }
                    continuation.invokeOnCancellation {
                        completed = true
                        openPreviewStreamListener = null
                    }
                }
            }
            if (result == null) {
                logger.w("openPreviewStream timeout after ${previewOpenTimeoutMs}ms")
                openPreviewStreamListener = null
                return false
            }
            return result
        } finally {
            isOpeningPreviewStream = false
        }
    }

    fun isCaptureReady(): Boolean = ::cameraOfflineData.isInitialized && !needsReinitAfterDisconnect

    private suspend fun checkCameraSensorMode(): Boolean {
        logger.d("checkCameraSensorMode function invoke")

        if (instaCameraManager.isCameraDualSensorMode) {
            logger.d("checkCameraSensorMode already panorama")
            return true
        }
        return suspendCancellableCoroutine {
            instaCameraManager.switchPanoramaSensorMode(object : ICameraOperateCallback {
                override fun onSuccessful() = it.resume(true)
                override fun onFailed() = it.resume(false)
                override fun onCameraConnectError() = it.resume(false)
            })
        }
    }

    private suspend fun fetchCameraOptions(): Boolean {
        logger.d("fetchCameraOptions function invoke")
        isFetchingOptions = true
        val result = suspendCancellableCoroutine {
            instaCameraManager.fetchCameraOptions(object : ICameraOperateCallback {
                override fun onSuccessful() = it.resume(true)
                override fun onFailed() = it.resume(false)
                override fun onCameraConnectError() = it.resume(false)
            })
        }
        isFetchingOptions = false
        return result
    }

    private suspend fun initCameraSupportConfig(): Boolean {
        // http通信需要先绑定相机网络
        NetworkManager.cameraNet?.let { connectivityManager.bindProcessToNetwork(it) } ?: return false
        return suspendCancellableCoroutine {
            logger.d("initCameraSupportConfig function invoke")
            instaCameraManager.initCameraSupportConfig(object : ICaptureSupportConfigCallback {
                override fun onComplete() {
                    logger.d("initCameraSupportConfig success")
                    // http通信结束，解除相机网络绑定
                    connectivityManager.bindProcessToNetwork(null)
                    it.resume(true)
                }

                override fun onFailed(s: String) {
                    logger.d("initCameraSupportConfig failed : $s")
                    // http通信结束，解除相机网络绑定
                    connectivityManager.bindProcessToNetwork(null)
                    it.resume(false)
                }
            })
        }
    }

    fun closePreviewStream() {
        instaCameraManager.closePreviewStream()
        instaCameraManager.setPreviewStatusChangedListener(null)
    }

    /** Call when camera disconnects so we don't hold stale stream/pipeline. Keeps listener so reconnect can receive onOpened. */
    fun cleanupOnDisconnect() {
        instaCameraManager.closePreviewStream()
        instaCameraManager.setPipeline(null)
        instaCameraManager.setPreviewStatusChangedListener(this)
    }

    fun recoverPreviewAfterReconnect() {
        if (!::cameraOfflineData.isInitialized || isRecoveringPreview || needsReinitAfterDisconnect) return
        viewModelScope.launch {
            isRecoveringPreview = true
            try {
                if (pendingStopSyncAfterReconnect || (instaCameraManager.isCameraWorking && !appRecordingActive)) {
                    stopCurrentCaptureBestEffort()
                }
                val previewOpened = instaCameraManager.previewStatus == InstaCameraManager.PREVIEW_STATUS_OPENED
                if (previewOpened) {
                    emitRestartPlayerEvent(force = true)
                } else {
                    val isLiveMode = cameraOfflineData.currentCaptureMode.isLiveMode
                    val opened = openPreviewStream(isReopen = false, isLive = isLiveMode, isRecord = false)
                    if (!opened && isPrimaryConnected()) {
                        delay(350)
                        openPreviewStream(isReopen = true, isLive = isLiveMode, isRecord = false)
                    }
                }
                updateSDRemaining()
            } finally {
                isRecoveringPreview = false
            }
        }
    }


    override fun onCameraStatusChanged(enabled: Boolean, connectType: Int) {
        super.onCameraStatusChanged(enabled, connectType)
        val isPrimaryConnect = connectType == InstaCameraManager.CONNECT_TYPE_WIFI ||
                connectType == InstaCameraManager.CONNECT_TYPE_USB
        if (!isPrimaryConnect) return
        if (!enabled) {
            needsReinitAfterDisconnect = true
            if (appRecordingActive || instaCameraManager.isCameraWorking || pendingStopSyncAfterReconnect) {
                pendingStopSyncAfterReconnect = true
                emitEvent(CaptureEvent.RecordingInterruptedEvent("Camera disconnected while recording. Attempting to stop capture..."))
            }
            if (::cameraOfflineData.isInitialized) {
                cleanupOnDisconnect()
            }
            emitEvent(CameraWiFiDisconnectEvent)
            return
        }
        if (enabled && (pendingStopSyncAfterReconnect || (instaCameraManager.isCameraWorking && !appRecordingActive))) {
            viewModelScope.launch { stopCurrentCaptureBestEffort() }
        }
    }

    override fun onOpening() {
        logger.d("onOpening")
    }

    override fun onOpened() {
        logger.d("onOpened")
        isStreamOpened = true
        if (!instaCameraManager.isCameraWorking) {
            emitRestartPlayerEvent(force = true)
        }
        openPreviewStreamListener?.invoke(true)
    }

    override fun onIdle() {
        logger.d("onIdle")
        isStreamOpened = false
        emitEvent(CaptureEvent.CameraPreviewStreamClosed)
    }

    override fun onError() {
        logger.d("onError")
        isStreamOpened = false
        openPreviewStreamListener?.invoke(false)
    }

    override fun onGyroData(data: List<GyroData>) {
        onCameraGyroDataListener?.invoke(data)
    }

    override fun onCleared() {
        isFetchingOptions = false
        onCameraGyroDataListener = null
        instaCameraManager.setPreviewStatusChangedListener(null)
        instaCameraManager.setCaptureStatusListener(null)
        instaCameraManager.setCameraLockScreen(false)
        super.onCleared()
    }

    fun setOnCameraGyroDataListener(listener: ((List<GyroData>) -> Unit)?) {
        onCameraGyroDataListener = listener
    }

    override fun onCaptureStarting() {
        emitEvent(
            CaptureEvent.CameraCaptureEvent(
                captureMode = cameraOfflineData.currentCaptureMode,
                isSingleClickAction = isSingleClickAction(),
                CaptureEvent.CaptureStatus.STARTING
            )
        )
    }

    override fun onCaptureWorking() {
        appRecordingActive = true
        emitEvent(
            CaptureEvent.CameraCaptureEvent(
                captureMode = cameraOfflineData.currentCaptureMode,
                isSingleClickAction = isSingleClickAction(),
                CaptureEvent.CaptureStatus.WORKING
            )
        )
    }

    override fun onCaptureStopping() {
        emitEvent(
            CaptureEvent.CameraCaptureEvent(
                captureMode = cameraOfflineData.currentCaptureMode,
                isSingleClickAction = isSingleClickAction(),
                CaptureEvent.CaptureStatus.STOPPING
            )
        )
    }

    override fun onCaptureFinish(paths: Array<String>?) {
        appRecordingActive = false
        pendingStopSyncAfterReconnect = false
        emitEvent(
            CaptureEvent.CameraCaptureEvent(
                captureMode = cameraOfflineData.currentCaptureMode,
                isSingleClickAction = isSingleClickAction(),
                CaptureEvent.CaptureStatus.FINISH,
                capturedPaths = paths
            )
        )
        onCaptureFinishEnd()
        updateSDRemaining(true)
    }

    private fun onCaptureFinishEnd() {
        viewModelScope.launch {
            if (instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == true) {
                return@launch
            }
            if (cameraOfflineData.currentCaptureMode.isVideoMode || cameraOfflineData.currentCaptureMode in arrayOf(
                    CaptureMode.INTERVAL_SHOOTING,
                    CaptureMode.STARLAPSE_SHOOTING
                )
            ) {
                openPreviewStream(isReopen = true)
            } else {
                if (cameraOfflineData.currentCaptureMode.isPhotoMode) {
                    // 拍照时相机有内部切换H264/H265的bug，检测到发生变化后重启预览
                    val oldIsH265 = instaCameraManager.isH265StreamEncode
                    fetchCameraOptions()
                    if (instaCameraManager.isH265StreamEncode != oldIsH265) {
                        openPreviewStream(isReopen = true)
                    }
                }
                if (instaCameraManager.previewStatus == InstaCameraManager.PREVIEW_STATUS_OPENED) {
                    setOfflineCaptureSettingValueToCamera()
                }
            }
        }
    }

    override fun onCaptureError(i: Int) {
        appRecordingActive = false
        if (!isPrimaryConnected()) {
            // SDK may dispatch capture error before we can send stop command.
            // Keep stop-sync queued for the next reconnect.
            pendingStopSyncAfterReconnect = true
        }
        emitEvent(CaptureEvent.CameraCaptureEvent(captureMode = cameraOfflineData.currentCaptureMode, isSingleClickAction = isSingleClickAction(), errorCode = i))
    }

    override fun onCaptureTimeChanged(captureTime: Long) {
        val timeLapseWorking = instaCameraManager.isCameraWorking(CaptureMode.TIMELAPSE)
        if (timeLapseWorking) {
            val recordResolution = instaCameraManager.getRecordResolution(CaptureMode.TIMELAPSE)
            val interval = instaCameraManager.getInterval(CaptureMode.TIMELAPSE)
            // 计算成片时长
            val videoTime = ((captureTime / interval.nativeValue) / recordResolution.fps) * 1000
            emitEvent(
                CaptureEvent.CameraCaptureEvent(
                    captureMode = cameraOfflineData.currentCaptureMode,
                    isSingleClickAction = isSingleClickAction(),
                    CaptureEvent.CaptureStatus.RECORD_TIME,
                    captureTime,
                    videoTime
                )
            )
        } else {
            emitEvent(
                CaptureEvent.CameraCaptureEvent(
                    captureMode = cameraOfflineData.currentCaptureMode,
                    isSingleClickAction = isSingleClickAction(),
                    CaptureEvent.CaptureStatus.RECORD_TIME,
                    recordTime = captureTime
                )
            )
        }
    }

    override fun onCaptureCountChanged(captureCount: Int) {
        emitEvent(
            CaptureEvent.CameraCaptureEvent(
                captureMode = cameraOfflineData.currentCaptureMode,
                isSingleClickAction = isSingleClickAction(),
                CaptureEvent.CaptureStatus.CAPTURE_COUNT,
                captureCount = captureCount
            )
        )
    }

    override fun onCameraPreviewStreamParamsChanged(isPreviewStreamParamsChanged: Boolean) {
        if (instaCameraManager.cameraConnectedType != InstaCameraManager.CONNECT_TYPE_WIFI) return
        if (isFetchingOptions) return
        if (!isPreviewStreamParamsChanged) return
        val now = System.currentTimeMillis()
        if (now - lastPreviewParamsEventAtMs < 900) return
        lastPreviewParamsEventAtMs = now

        emitEvent(CaptureEvent.CameraPreviewStreamParamsChangedEvent)

    }

    fun cameraPreviewStreamParamsChanged(playerView: InstaCapturePlayerView) {
        // 预览编码格式改变则重启解码器和播放器
        if (isStreamOpened && instaCameraManager.isH265StreamEncode != (instaCameraManager.videoEncodeType == InstaCameraManager.ENCODE_265)) {
            instaCameraManager.setStreamEncode()
            emitRestartPlayerEvent()
            return
        }

        if (playerView.isPlaying) {
            // 预览防抖开关改变则重启播放器
            if (isPreviewFileTypeChange(playerView)) {
                viewModelScope.launch {
                    fetchCameraOptions()
                    emitRestartPlayerEvent()
                }
                return
            }

            val captureMode = cameraOfflineData.currentCaptureMode

            val isFlowStateOn = instaCameraManager.isFlowstateOn(cameraOfflineData.currentCaptureMode)

            val assetInfo = instaCameraManager.supportConfig?.getConvertAssetInfo(captureMode, isFlowStateOn)

            val assetInfoStab = instaCameraManager.supportConfig?.getStabConvertAssetInfo(captureMode, isFlowStateOn)

            val stabOffset = assetInfoStab?.let { InstaCapturePlayerView.getPlayerOffsetData(it).offsetV1 }

            // WindowCropInfo参数变化刷新Offset
            val shouldUpdateWindowCrop = if (assetInfo != null || stabOffset != null) shouldUpdateWindowCrop(playerView, assetInfo!!, stabOffset!!) else false

            val windowCropInfo = if (shouldUpdateWindowCrop && assetInfo != null) {
                createWindowCropInfo(assetInfo!!)
            } else null

            val offsetData = if (shouldUpdateWindowCrop) InstaCapturePlayerView.getPlayerOffsetData(assetInfo) else null

            // 预览分辨率改变则更新播放器分辨率
            val resolution = instaCameraManager.curFirstStreamResolution?.takeIf {
                it.width != playerView.previewWidth || it.height != playerView.previewHeight || it.fps != playerView.previewFps
            }

            logger.d("cameraPreviewStreamParamsChanged   windowCropInfo=$windowCropInfo   offsetData=$offsetData   stabOffset=$stabOffset   resolution=$resolution")
            emitEvent(CaptureEvent.UpdatePlayerViewParamsEvent(windowCropInfo, offsetData, stabOffset, resolution))
        }
    }

    /**
     * 检查窗口裁剪信息是否需要更新
     */
    private fun shouldUpdateWindowCrop(playerView: InstaCapturePlayerView, assetInfo: AssetInfo, stabOffset: String): Boolean {
        val cropInfo = playerView.windowCropInfo ?: return true
        return assetInfo.cropWindowSrcWidth != cropInfo.srcWidth
                || assetInfo.cropWindowSrcHeight != cropInfo.srcHeight
                || assetInfo.cropWindowDstWidth != cropInfo.desWidth
                || assetInfo.cropWindowDstHeight != cropInfo.desHeight
                || assetInfo.cropOffsetX != cropInfo.offsetX
                || assetInfo.cropOffsetY != cropInfo.offsetY
                || !Objects.equals(stabOffset, playerView.stabOffset)
    }

    /**
     * 创建窗口裁剪信息对象
     */
    private fun createWindowCropInfo(assetInfo: AssetInfo): WindowCropInfo {
        return WindowCropInfo().apply {
            srcWidth = assetInfo.cropWindowSrcWidth
            srcHeight = assetInfo.cropWindowSrcHeight
            desWidth = assetInfo.cropWindowDstWidth
            desHeight = assetInfo.cropWindowDstHeight
            offsetX = assetInfo.cropOffsetX
            offsetY = assetInfo.cropOffsetY
        }
    }

    private fun isPreviewFileTypeChange(playerView: InstaCapturePlayerView): Boolean {
        val isFlowStateOn = instaCameraManager.isFlowstateOn(cameraOfflineData.currentCaptureMode)
        return instaCameraManager.supportConfig?.getPreviewFileType(cameraOfflineData.currentCaptureMode, isFlowStateOn) != playerView.fileType
    }

    fun supportPreview(): Boolean {
        val captureMode = cameraOfflineData.currentCaptureMode
        if (!instaCameraManager.isCameraWorking) return true
        return captureMode != CaptureMode.TIME_SHIFT
                && captureMode != CaptureMode.TIMELAPSE
                && instaCameraManager.supportConfig?.supportNewCaptureControlFlow() == true
    }

    private fun startConnectionWatchdog() {
        if (watchdogStarted) return
        watchdogStarted = true
        viewModelScope.launch {
            while (isActive) {
                delay(1800)
                if (!::cameraOfflineData.isInitialized) continue
                val isPrimaryConnected = instaCameraManager.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_WIFI ||
                        instaCameraManager.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_USB
                if (appRecordingActive && !isPrimaryConnected && !pendingStopSyncAfterReconnect) {
                    pendingStopSyncAfterReconnect = true
                    emitEvent(CaptureEvent.RecordingInterruptedEvent("Camera disconnected while recording. Reconnect to stop capture safely."))
                }
                if (pendingStopSyncAfterReconnect && isPrimaryConnected) {
                    stopCurrentCaptureBestEffort()
                }
                val now = System.currentTimeMillis()
                val previewOpened = instaCameraManager.previewStatus == InstaCameraManager.PREVIEW_STATUS_OPENED
                if (isPrimaryConnected && !instaCameraManager.isCameraWorking && !previewOpened && !isRecoveringPreview && now - lastAutoRecoverAtMs > 4000) {
                    lastAutoRecoverAtMs = now
                    recoverPreviewAfterReconnect()
                }
            }
        }
    }

    private suspend fun stopCurrentCaptureBestEffort() {
        if (!::cameraOfflineData.isInitialized) return
        if (!isPrimaryConnected()) {
            pendingStopSyncAfterReconnect = true
            return
        }
        val mode = cameraOfflineData.currentCaptureMode
        if (mode.isLiveMode) {
            stopLive()
        } else if (!isSingleClickAction(mode)) {
            stopRecord(mode)
        }
        // Give SDK time to dispatch callbacks before we attempt preview recovery.
        delay(300)
        if (!instaCameraManager.isCameraWorking && isPrimaryConnected()) {
            appRecordingActive = false
            pendingStopSyncAfterReconnect = false
        } else {
            pendingStopSyncAfterReconnect = true
        }
    }

    private fun isPrimaryConnected(): Boolean {
        return instaCameraManager.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_WIFI ||
                instaCameraManager.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_USB
    }

    private fun emitRestartPlayerEvent(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (now - lastRestartEmitAtMs < 800) return
        if (!force && instaCameraManager.isCameraWorking) return
        if (!force && now - lastRestartEmitAtMs < 2200) return
        lastRestartEmitAtMs = now
        emitEvent(CaptureEvent.RestartPlayerViewEvent)
    }
}
